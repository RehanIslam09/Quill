package dev.quill.workers.execution;

/**
 * Unchecked exception thrown when a running worker loses job lease ownership or
 * its cooperative {@code BatchCancellationToken} is triggered during execution.
 */
public class JobOwnershipLostException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JobOwnershipLostException(String message) {
        super(message);
    }
}
