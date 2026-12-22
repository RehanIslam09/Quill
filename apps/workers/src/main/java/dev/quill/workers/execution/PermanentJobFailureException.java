package dev.quill.workers.execution;

/**
 * Unchecked exception indicating a non-retryable job payload or validation failure
 * (e.g. missing repository version, malformed target SHA, or unsupported job type).
 */
public class PermanentJobFailureException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PermanentJobFailureException(String message) {
        super(message);
    }

    public PermanentJobFailureException(String message, Throwable cause) {
        super(message, cause);
    }
}
