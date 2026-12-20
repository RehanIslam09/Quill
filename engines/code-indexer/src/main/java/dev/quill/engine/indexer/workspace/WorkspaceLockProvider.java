package dev.quill.engine.indexer.workspace;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Provides exclusive per-repository locking across threads and local OS processes.
 */
public interface WorkspaceLockProvider {

    interface LockHandle extends AutoCloseable {
        @Override
        void close();
    }

    LockHandle acquireLock(UUID repositoryId, Duration timeout);

    Optional<LockHandle> tryAcquireLock(UUID repositoryId);
}
