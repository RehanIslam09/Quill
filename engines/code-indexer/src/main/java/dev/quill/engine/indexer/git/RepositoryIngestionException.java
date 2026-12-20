package dev.quill.engine.indexer.git;

/**
 * Typed exception for repository acquisition, workspace management, and revision checkout failures.
 */
public class RepositoryIngestionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum FailureKind {
        INVALID_REMOTE_URL(false),
        PATH_SECURITY_VIOLATION(false),
        AUTHENTICATION_FAILED(false),
        REVISION_NOT_FOUND(false),
        CORRUPTED_WORKSPACE(true),
        TRANSIENT_NETWORK_ERROR(true),
        LOCK_TIMEOUT(true),
        IO_ERROR(true);

        private final boolean retryable;

        FailureKind(boolean retryable) {
            this.retryable = retryable;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }

    private final FailureKind failureKind;

    public RepositoryIngestionException(FailureKind failureKind, String message) {
        super(message);
        this.failureKind = failureKind;
    }

    public RepositoryIngestionException(FailureKind failureKind, String message, Throwable cause) {
        super(message, cause);
        this.failureKind = failureKind;
    }

    public FailureKind getFailureKind() {
        return failureKind;
    }

    public boolean isRetryable() {
        return failureKind.isRetryable();
    }
}
