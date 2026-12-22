package dev.quill.workers.execution;

import java.util.UUID;

/**
 * Thrown when another live worker holds an active lease to index the target repository version.
 * Causes {@link WorkerJobExecutor} to defer the job without consuming an attempt or downgrading version state.
 */
public class ConcurrentVersionIndexingException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final UUID repositoryVersionId;
    private final UUID activeOwnerJobId;

    public ConcurrentVersionIndexingException(UUID repositoryVersionId, UUID activeOwnerJobId, String message) {
        super(message);
        this.repositoryVersionId = repositoryVersionId;
        this.activeOwnerJobId = activeOwnerJobId;
    }

    public UUID getRepositoryVersionId() {
        return repositoryVersionId;
    }

    public UUID getActiveOwnerJobId() {
        return activeOwnerJobId;
    }
}
