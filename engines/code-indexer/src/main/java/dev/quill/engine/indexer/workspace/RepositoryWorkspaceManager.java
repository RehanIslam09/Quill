package dev.quill.engine.indexer.workspace;

import dev.quill.engine.indexer.diff.DiffLimits;
import dev.quill.engine.indexer.diff.ThreeDotDiffResult;
import dev.quill.engine.indexer.git.GitCredentialProvider;
import dev.quill.engine.indexer.git.GitRepositoryClient;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.engine.indexer.git.WorkspacePathGuard;
import dev.quill.engine.indexer.workspace.WorkspaceLockProvider.LockHandle;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manages controlled local Git workspaces with per-repository locking,
 * corruption recovery, exact SHA checkout, and safe idempotent cleanup.
 */
public class RepositoryWorkspaceManager {

    private static final Logger LOG = LoggerFactory.getLogger(RepositoryWorkspaceManager.class);

    /**
     * Exclusive, auto-closeable lease on a managed repository workspace.
     */
    public final class AcquiredWorkspace implements AutoCloseable {

        private RepositoryWorkspace workspace;
        private final LockHandle lockHandle;
        private boolean closed = false;

        private AcquiredWorkspace(RepositoryWorkspace workspace, LockHandle lockHandle) {
            this.workspace = workspace;
            this.lockHandle = lockHandle;
        }

        public RepositoryWorkspace workspace() {
            return workspace;
        }

        public String ensureRevisionAvailable(String commitSha) {
            return revisionResolver.ensureCommitAvailable(
                    workspace.repositoryId(), workspace.workspaceDirectory(), workspace.remoteUri(), commitSha);
        }

        public ThreeDotDiffResult computeThreeDotDiff(
                String baseSha,
                String headSha,
                DiffLimits limits,
                BooleanSupplier cancellationCheck) {
            if (closed) {
                throw new IllegalStateException("Workspace lease already closed");
            }
            return gitClient.computeThreeDotDiff(
                    workspace.workspaceDirectory(), baseSha, headSha, limits, cancellationCheck);
        }

        public String checkoutExactRevision(String commitSha) {
            String checkedOutSha = revisionResolver.checkoutExactRevision(
                    workspace.repositoryId(), workspace.workspaceDirectory(), workspace.remoteUri(), commitSha);
            this.workspace = new RepositoryWorkspace(
                    workspace.repositoryId(),
                    workspace.workspaceDirectory(),
                    workspace.remoteUri(),
                    checkedOutSha,
                    WorkspaceState.IN_USE,
                    workspace.acquiredAt(),
                    Instant.now(),
                    workspace.reused());
            writeMetadataQuietly(workspace);
            return checkedOutSha;
        }

        public void markFailed() {
            this.workspace = new RepositoryWorkspace(
                    workspace.repositoryId(),
                    workspace.workspaceDirectory(),
                    workspace.remoteUri(),
                    workspace.currentHeadSha(),
                    WorkspaceState.FAILED,
                    workspace.acquiredAt(),
                    Instant.now(),
                    workspace.reused());
            writeMetadataQuietly(workspace);
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                if (workspace.state() == WorkspaceState.IN_USE) {
                    var ready = new RepositoryWorkspace(
                            workspace.repositoryId(),
                            workspace.workspaceDirectory(),
                            workspace.remoteUri(),
                            workspace.currentHeadSha(),
                            WorkspaceState.READY,
                            workspace.acquiredAt(),
                            Instant.now(),
                            workspace.reused());
                    writeMetadataQuietly(ready);
                }
            } finally {
                try {
                    lockHandle.close();
                } finally {
                    concurrencyLimiter.release();
                }
            }
        }
    }

    private final WorkspacePathGuard pathGuard;
    private final RemoteRepositoryValidator validator;
    private final GitRepositoryClient gitClient;
    private final GitCredentialProvider credentialProvider;
    private final WorkspaceLockProvider lockProvider;
    private final GitRevisionResolver revisionResolver;
    private final Semaphore concurrencyLimiter;
    private final Duration lockTimeout;

    public RepositoryWorkspaceManager(
            WorkspacePathGuard pathGuard,
            RemoteRepositoryValidator validator,
            GitRepositoryClient gitClient,
            GitCredentialProvider credentialProvider,
            WorkspaceLockProvider lockProvider,
            int maxConcurrentOperations,
            Duration lockTimeout) {
        this.pathGuard = Objects.requireNonNull(pathGuard, "pathGuard must not be null");
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
        this.gitClient = Objects.requireNonNull(gitClient, "gitClient must not be null");
        this.credentialProvider = Objects.requireNonNull(credentialProvider, "credentialProvider must not be null");
        this.lockProvider = Objects.requireNonNull(lockProvider, "lockProvider must not be null");
        this.revisionResolver = new GitRevisionResolver(gitClient, credentialProvider, validator);
        this.concurrencyLimiter = new Semaphore(Math.max(1, maxConcurrentOperations));
        this.lockTimeout = Objects.requireNonNull(lockTimeout, "lockTimeout must not be null");
    }

    public AcquiredWorkspace acquireWorkspace(UUID repositoryId, String rawRemoteUrl) {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        String safeKey = validator.validateRepositoryKey(repositoryId.toString());
        URI remoteUri = validator.validateRemoteUri(rawRemoteUrl);
        Path repoDir = pathGuard.resolveContainedPath("repositories", safeKey);

        boolean permitAcquired = false;
        try {
            permitAcquired = concurrencyLimiter.tryAcquire(lockTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!permitAcquired) {
                throw new RepositoryIngestionException(
                        FailureKind.LOCK_TIMEOUT,
                        "Exceeded max concurrent workspace operations");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RepositoryIngestionException(
                    FailureKind.LOCK_TIMEOUT, "Interrupted waiting for workspace concurrency permit", ex);
        }

        LockHandle lockHandle = null;
        try {
            lockHandle = lockProvider.acquireLock(repositoryId, lockTimeout);
            Instant now = Instant.now();
            boolean existedValid = gitClient.isValidRepository(repoDir, remoteUri);
            boolean reused = false;

            if (existedValid) {
                var creds = credentialProvider.resolveCredentials(repositoryId, remoteUri);
                try {
                    gitClient.fetchUpdates(repoDir, remoteUri, creds);
                    reused = true;
                } catch (RepositoryIngestionException fetchEx) {
                    if (fetchEx.getFailureKind() != FailureKind.CORRUPTED_WORKSPACE) {
                        throw fetchEx;
                    }
                    LOG.warn("Recovering corrupted workspace via clean reclone repositoryId={}", repositoryId);
                    pathGuard.deleteRecursivelyWithinRoot(repoDir);
                    existedValid = false;
                }
            } else if (Files.exists(repoDir)) {
                LOG.warn("Cleaning incomplete workspace before clone repositoryId={}", repositoryId);
                pathGuard.deleteRecursivelyWithinRoot(repoDir);
            }

            if (!existedValid) {
                writeStateMarker(repoDir, repositoryId, remoteUri, WorkspaceState.CREATING, now, now);
                var creds = credentialProvider.resolveCredentials(repositoryId, remoteUri);
                gitClient.cloneRepository(remoteUri, repoDir, creds);
            }

            Instant acquiredAt = readAcquiredAt(repositoryId).orElse(now);
            String headSha = gitClient.getHeadCommit(repoDir).orElse(null);
            var workspace = new RepositoryWorkspace(
                    repositoryId, repoDir, remoteUri, headSha, WorkspaceState.IN_USE, acquiredAt, now, reused);
            writeMetadataQuietly(workspace);
            return new AcquiredWorkspace(workspace, lockHandle);
        } catch (IOException ex) {
            releaseOnFailure(lockHandle);
            throw new RepositoryIngestionException(
                    FailureKind.IO_ERROR, "Workspace filesystem preparation failed", ex);
        } catch (RuntimeException ex) {
            releaseOnFailure(lockHandle);
            throw ex;
        }
    }

    /**
     * Safely and idempotently deletes a workspace if it is not currently in use.
     *
     * @return true if deleted or already absent, false if skipped because workspace is locked/in use
     */
    public boolean cleanupWorkspace(UUID repositoryId) {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        String safeKey = validator.validateRepositoryKey(repositoryId.toString());
        Path repoDir = pathGuard.resolveContainedPath("repositories", safeKey);

        Optional<LockHandle> lockOpt = lockProvider.tryAcquireLock(repositoryId);
        if (lockOpt.isEmpty()) {
            return false;
        }
        try (LockHandle lock = lockOpt.get()) {
            Objects.requireNonNull(lock);
            if (!Files.exists(repoDir)) {
                return true;
            }
            if (readState(repositoryId).orElse(WorkspaceState.READY) == WorkspaceState.IN_USE) {
                return false;
            }
            pathGuard.deleteRecursivelyWithinRoot(repoDir);
            Files.deleteIfExists(metadataFileFor(repositoryId));
            return true;
        } catch (IOException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.IO_ERROR, "Failed to clean up workspace for repositoryId=" + repositoryId, ex);
        }
    }

    public int cleanupAbandonedWorkspaces(Duration maxIdleDuration) {
        Path reposRoot = pathGuard.resolveContainedPath("repositories");
        if (!Files.isDirectory(reposRoot)) {
            return 0;
        }
        Instant cutoff = Instant.now().minus(maxIdleDuration);
        int cleaned = 0;
        try (var stream = Files.list(reposRoot)) {
            for (Path dir : stream.toList()) {
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                UUID repoId;
                try {
                    repoId = UUID.fromString(dir.getFileName().toString());
                } catch (IllegalArgumentException ex) {
                    continue;
                }
                Instant lastUsed = readLastUsedAt(repoId).orElse(Instant.EPOCH);
                if (lastUsed.isBefore(cutoff) && cleanupWorkspace(repoId)) {
                    cleaned++;
                }
            }
        } catch (IOException ex) {
            LOG.warn("Failed scanning abandoned workspaces", ex);
        }
        return cleaned;
    }

    private void releaseOnFailure(LockHandle lockHandle) {
        try {
            if (lockHandle != null) {
                lockHandle.close();
            }
        } finally {
            concurrencyLimiter.release();
        }
    }

    private void writeStateMarker(
            Path repoDir, UUID repositoryId, URI remoteUri, WorkspaceState state, Instant acquiredAt, Instant lastUsed)
            throws IOException {
        Files.createDirectories(repoDir);
        writeMetadata(new RepositoryWorkspace(
                repositoryId, repoDir, remoteUri, null, state, acquiredAt, lastUsed, false));
    }

    private void writeMetadataQuietly(RepositoryWorkspace workspace) {
        try {
            writeMetadata(workspace);
        } catch (IOException ex) {
            LOG.warn("Unable to write workspace metadata for repositoryId={}", workspace.repositoryId(), ex);
        }
    }

    private void writeMetadata(RepositoryWorkspace workspace) throws IOException {
        Properties props = new Properties();
        props.setProperty("repositoryId", workspace.repositoryId().toString());
        props.setProperty("remoteUri", workspace.remoteUri().toString());
        props.setProperty("state", workspace.state().name());
        props.setProperty("acquiredAt", workspace.acquiredAt().toString());
        props.setProperty("lastUsedAt", workspace.lastUsedAt().toString());
        if (workspace.currentHeadSha() != null) {
            props.setProperty("currentHeadSha", workspace.currentHeadSha());
        }
        Path metaFile = metadataFileFor(workspace.repositoryId());
        Files.createDirectories(metaFile.getParent());
        try (var out = Files.newOutputStream(metaFile)) {
            props.store(out, "Quill managed workspace metadata");
        }
    }

    private Path metadataFileFor(UUID repositoryId) {
        String safeKey = validator.validateRepositoryKey(repositoryId.toString());
        return pathGuard.resolveContainedPath("metadata", safeKey + ".properties");
    }

    private Optional<WorkspaceState> readState(UUID repositoryId) {
        return readMetadata(repositoryId).map(p -> p.getProperty("state")).map(WorkspaceState::valueOf);
    }

    private Optional<Instant> readAcquiredAt(UUID repositoryId) {
        return readMetadata(repositoryId).map(p -> p.getProperty("acquiredAt")).map(Instant::parse);
    }

    private Optional<Instant> readLastUsedAt(UUID repositoryId) {
        return readMetadata(repositoryId).map(p -> p.getProperty("lastUsedAt")).map(Instant::parse);
    }

    private Optional<Properties> readMetadata(UUID repositoryId) {
        Path metaFile = metadataFileFor(repositoryId);
        if (!Files.isRegularFile(metaFile)) {
            return Optional.empty();
        }
        Properties props = new Properties();
        try (var in = Files.newInputStream(metaFile)) {
            props.load(in);
            return Optional.of(props);
        } catch (IOException ex) {
            return Optional.empty();
        }
    }
}
