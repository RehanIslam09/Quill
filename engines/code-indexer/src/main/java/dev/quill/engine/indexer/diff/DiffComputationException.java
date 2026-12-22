package dev.quill.engine.indexer.diff;

import java.util.Objects;

/**
 * Typed failure thrown when three-dot PR diff computation cannot proceed reliably.
 */
public class DiffComputationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum DiffFailureKind {
        INVALID_REVISION(false),
        REVISION_NOT_FOUND(false),
        NO_MERGE_BASE(false),
        CRISS_CROSS_MERGE_BASE_FAILED(false),
        CANCELLED(false),
        CORRUPT_OBJECT(false),
        TIMEOUT(true),
        IO_ERROR(true);

        private final boolean retryable;

        DiffFailureKind(boolean retryable) {
            this.retryable = retryable;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }

    private final DiffFailureKind failureKind;

    public DiffComputationException(DiffFailureKind failureKind, String message) {
        super(message);
        this.failureKind = Objects.requireNonNull(failureKind, "failureKind must not be null");
    }

    public DiffComputationException(DiffFailureKind failureKind, String message, Throwable cause) {
        super(message, cause);
        this.failureKind = Objects.requireNonNull(failureKind, "failureKind must not be null");
    }

    public DiffFailureKind getFailureKind() {
        return failureKind;
    }

    public boolean isRetryable() {
        return failureKind.isRetryable();
    }
}
