package dev.quill.engine.indexer.workspace;

import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.engine.indexer.git.WorkspacePathGuard;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Combines intra-JVM {@link ReentrantLock} with OS-level {@link FileChannel#lock()}
 * to synchronize workspace access across both threads and co-located worker processes.
 */
public class FileChannelWorkspaceLockProvider implements WorkspaceLockProvider {

    private final WorkspacePathGuard pathGuard;
    private final ConcurrentHashMap<UUID, ReentrantLock> jvmLocks = new ConcurrentHashMap<>();

    public FileChannelWorkspaceLockProvider(WorkspacePathGuard pathGuard) {
        this.pathGuard = Objects.requireNonNull(pathGuard, "pathGuard must not be null");
    }

    @Override
    public LockHandle acquireLock(UUID repositoryId, Duration timeout) {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        ReentrantLock jvmLock = jvmLocks.computeIfAbsent(repositoryId, k -> new ReentrantLock(true));
        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        boolean jvmAcquired = false;
        try {
            jvmAcquired = jvmLock.tryLock(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!jvmAcquired) {
                throw new RepositoryIngestionException(
                        FailureKind.LOCK_TIMEOUT,
                        "Timed out waiting for JVM workspace lock for repositoryId=" + repositoryId);
            }
            Path lockFile = prepareLockFile(repositoryId);
            FileChannel channel = FileChannel.open(
                    lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock fileLock = acquireFileLockWithTimeout(channel, deadlineNanos, repositoryId);
            return () -> releaseAll(jvmLock, channel, fileLock);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (jvmAcquired) {
                jvmLock.unlock();
            }
            throw new RepositoryIngestionException(
                    FailureKind.LOCK_TIMEOUT, "Interrupted while acquiring workspace lock", ex);
        } catch (IOException ex) {
            if (jvmAcquired) {
                jvmLock.unlock();
            }
            throw new RepositoryIngestionException(
                    FailureKind.IO_ERROR, "Failed to open workspace lock file", ex);
        } catch (RuntimeException ex) {
            if (jvmAcquired) {
                jvmLock.unlock();
            }
            throw ex;
        }
    }

    @Override
    public Optional<LockHandle> tryAcquireLock(UUID repositoryId) {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        ReentrantLock jvmLock = jvmLocks.computeIfAbsent(repositoryId, k -> new ReentrantLock(true));
        if (!jvmLock.tryLock()) {
            return Optional.empty();
        }
        try {
            Path lockFile = prepareLockFile(repositoryId);
            FileChannel channel = FileChannel.open(
                    lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock fileLock = channel.tryLock();
            if (fileLock == null) {
                channel.close();
                jvmLock.unlock();
                return Optional.empty();
            }
            return Optional.of(() -> releaseAll(jvmLock, channel, fileLock));
        } catch (OverlappingFileLockException | IOException ex) {
            jvmLock.unlock();
            return Optional.empty();
        }
    }

    private Path prepareLockFile(UUID repositoryId) throws IOException {
        Path locksDir = pathGuard.resolveContainedPath("locks");
        Files.createDirectories(locksDir);
        return pathGuard.resolveContainedPath("locks", repositoryId + ".lock");
    }

    private static FileLock acquireFileLockWithTimeout(
            FileChannel channel, long deadlineNanos, UUID repositoryId)
            throws IOException, InterruptedException {
        while (true) {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    return lock;
                }
            } catch (OverlappingFileLockException ignored) {
                // Retry until deadline
            }
            if (System.nanoTime() >= deadlineNanos) {
                channel.close();
                throw new RepositoryIngestionException(
                        FailureKind.LOCK_TIMEOUT,
                        "Timed out waiting for OS file lock for repositoryId=" + repositoryId);
            }
            Thread.sleep(25L);
        }
    }

    private static void releaseAll(ReentrantLock jvmLock, FileChannel channel, FileLock fileLock) {
        try {
            if (fileLock != null && fileLock.isValid()) {
                fileLock.release();
            }
        } catch (IOException ignored) {
            // Best-effort release
        } finally {
            try {
                if (channel != null && channel.isOpen()) {
                    channel.close();
                }
            } catch (IOException ignored) {
                // Best-effort close
            } finally {
                if (jvmLock.isHeldByCurrentThread()) {
                    jvmLock.unlock();
                }
            }
        }
    }
}
