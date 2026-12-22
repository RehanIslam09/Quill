package dev.quill.workers.ingestion;

import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.engine.indexer.workspace.RepositoryWorkspaceManager;
import dev.quill.engine.indexer.workspace.RepositoryWorkspaceManager.AcquiredWorkspace;
import dev.quill.workers.execution.PermanentJobFailureException;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerJobRepository.PrIngestionContext;
import dev.quill.workers.persistence.WorkerJobRepository.RepositoryIndexContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Orchestrates Phase 2A repository acquisition and exact revision SHA verification
 * for both {@code ANALYZE_PR} and {@code INDEX_REPOSITORY} jobs.
 */
@Service
public class RepositoryIngestionService {

    private static final Pattern SHA1_HEX_PATTERN = Pattern.compile("^[0-9a-fA-F]{40}$");

    /**
     * Auto-closeable lease holding the per-repository workspace lock while Phase 2B readers
     * inspect the checked-out files or switch between base and head revisions.
     */
    public static final class PrWorkspaceLease implements AutoCloseable {

        private final AcquiredWorkspace acquiredWorkspace;
        private final RepositoryIngestionResult result;
        private final AtomicBoolean open = new AtomicBoolean(true);

        private PrWorkspaceLease(AcquiredWorkspace acquiredWorkspace, RepositoryIngestionResult result) {
            this.acquiredWorkspace = acquiredWorkspace;
            this.result = result;
        }

        public AcquiredWorkspace workspaceLease() {
            return acquiredWorkspace;
        }

        public RepositoryIngestionResult result() {
            return result;
        }

        public boolean isOpen() {
            return open.get();
        }

        @Override
        public void close() {
            if (open.compareAndSet(true, false)) {
                acquiredWorkspace.close();
            }
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(RepositoryIngestionService.class);

    private final WorkerJobRepository jobRepository;
    private final RepositoryWorkspaceManager workspaceManager;
    private final RemoteUrlResolver remoteUrlResolver;
    private final MeterRegistry meterRegistry;

    public RepositoryIngestionService(
            WorkerJobRepository jobRepository,
            RepositoryWorkspaceManager workspaceManager,
            RemoteUrlResolver remoteUrlResolver,
            MeterRegistry meterRegistry) {
        this.jobRepository = Objects.requireNonNull(jobRepository, "jobRepository must not be null");
        this.workspaceManager = Objects.requireNonNull(workspaceManager, "workspaceManager must not be null");
        this.remoteUrlResolver = Objects.requireNonNull(remoteUrlResolver, "remoteUrlResolver must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    public RepositoryIngestionResult ingestForPullRequestJob(ClaimedWorkerJob job) {
        try (var lease = acquireForPullRequestJob(job)) {
            return lease.result();
        }
    }

    public PrWorkspaceLease acquireForPullRequestJob(ClaimedWorkerJob job) {
        return acquireForPullRequestContext(requireValidPullRequestContext(job));
    }

    public PrIngestionContext requireValidPullRequestContext(ClaimedWorkerJob job) {
        Objects.requireNonNull(job, "job must not be null");
        if (job.pullRequestRevisionId() == null) {
            throw new RepositoryIngestionException(
                    FailureKind.REVISION_NOT_FOUND,
                    "ANALYZE_PR job missing pull_request_revision_id");
        }

        return jobRepository.loadPrIngestionContext(job.pullRequestRevisionId())
                .orElseThrow(() -> new RepositoryIngestionException(
                        FailureKind.REVISION_NOT_FOUND,
                        "Pull request revision not found: " + job.pullRequestRevisionId()));
    }

    public PrWorkspaceLease acquireForPullRequestContext(PrIngestionContext ctx) {
        Objects.requireNonNull(ctx, "ctx must not be null");
        return acquireAndVerify(
                ctx.repositoryId(),
                ctx.repositoryFullName(),
                ctx.revisionId(),
                ctx.baseSha(),
                ctx.headSha());
    }

    public RepositoryIndexContext requireValidRepositoryIndexContext(ClaimedWorkerJob job) {
        Objects.requireNonNull(job, "job must not be null");
        String targetSha = job.targetSha();
        if (targetSha == null || !SHA1_HEX_PATTERN.matcher(targetSha).matches()) {
            throw new PermanentJobFailureException(
                    "INDEX_REPOSITORY job has missing or invalid target_sha: " + job.id());
        }

        RepositoryIndexContext ctx = jobRepository.loadRepositoryIndexContext(job.id())
                .orElseThrow(() -> new PermanentJobFailureException(
                        "Repository context not found for INDEX_REPOSITORY job: " + job.id()));

        if (ctx.repositoryVersionId() == null || ctx.versionCommitSha() == null) {
            throw new PermanentJobFailureException(
                    "INDEX_REPOSITORY job missing linked repository_version_id: " + job.id());
        }
        if (!ctx.versionCommitSha().equals(targetSha)) {
            throw new PermanentJobFailureException(
                    "Target SHA mismatch for INDEX_REPOSITORY job " + job.id()
                            + ": job=" + targetSha + " version=" + ctx.versionCommitSha());
        }
        return ctx;
    }

    public PrWorkspaceLease acquireForRepositoryIndexJob(ClaimedWorkerJob job) {
        RepositoryIndexContext ctx = requireValidRepositoryIndexContext(job);
        return acquireForRepositoryIndexJob(job, ctx);
    }

    public PrWorkspaceLease acquireForRepositoryIndexJob(ClaimedWorkerJob job, RepositoryIndexContext ctx) {
        Objects.requireNonNull(job, "job must not be null");
        Objects.requireNonNull(ctx, "ctx must not be null");
        return acquireAndVerify(
                ctx.repositoryId(),
                ctx.repositoryFullName(),
                null,
                null,
                ctx.versionCommitSha());
    }

    private PrWorkspaceLease acquireAndVerify(
            UUID repositoryId,
            String repositoryFullName,
            UUID pullRequestRevisionId,
            String baseSha,
            String targetHeadSha) {
        String cloneUrl;
        try {
            cloneUrl = remoteUrlResolver.resolveCloneUrl(repositoryFullName);
        } catch (IllegalArgumentException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL, "Invalid repository full name", ex);
        }

        meterRegistry.counter("quill.workspace.acquire.attempts").increment();
        Timer.Sample sample = Timer.start(meterRegistry);

        AcquiredWorkspace lease = null;
        try {
            lease = workspaceManager.acquireWorkspace(repositoryId, cloneUrl);
            if (lease.workspace().reused()) {
                meterRegistry.counter("quill.workspace.reused").increment();
            }
            String verifiedBaseSha = baseSha != null ? lease.ensureRevisionAvailable(baseSha) : null;
            String verifiedHeadSha = lease.checkoutExactRevision(targetHeadSha);
            meterRegistry.counter("quill.workspace.checkout.success").increment();
            LOG.info(
                    "Acquired workspace and verified revisions repositoryId={} revisionId={} reused={}",
                    repositoryId, pullRequestRevisionId, lease.workspace().reused());

            var result = new RepositoryIngestionResult(
                    repositoryId,
                    pullRequestRevisionId,
                    verifiedBaseSha,
                    verifiedHeadSha,
                    lease.workspace().reused());
            return new PrWorkspaceLease(lease, result);
        } catch (RepositoryIngestionException ex) {
            if (lease != null) {
                lease.markFailed();
                lease.close();
            }
            meterRegistry.counter("quill.workspace.acquire.failure",
                    "kind", ex.getFailureKind().name()).increment();
            throw ex;
        } catch (RuntimeException ex) {
            if (lease != null) {
                lease.markFailed();
                lease.close();
            }
            throw ex;
        } finally {
            sample.stop(meterRegistry.timer("quill.workspace.acquire.duration"));
        }
    }
}
