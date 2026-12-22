package dev.quill.engine.indexer.git.github;

import java.util.Objects;

/**
 * Classified failure raised during GitHub App JWT minting or installation access-token exchange.
 * Error messages must never include private keys, JWTs, or installation access tokens.
 */
public class GitHubAppTokenException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum ErrorKind {
        NOT_CONFIGURED(false),
        INVALID_PRIVATE_KEY(false),
        INSTALLATION_NOT_FOUND(false),
        AUTHENTICATION_FAILED(false),
        INVALID_RESPONSE(false),
        RATE_LIMITED(true),
        TRANSIENT_API_ERROR(true);

        private final boolean retryable;

        ErrorKind(boolean retryable) {
            this.retryable = retryable;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }

    private final ErrorKind errorKind;

    public GitHubAppTokenException(ErrorKind errorKind, String message) {
        super(message);
        this.errorKind = Objects.requireNonNull(errorKind, "errorKind must not be null");
    }

    public GitHubAppTokenException(ErrorKind errorKind, String message, Throwable cause) {
        super(message, cause);
        this.errorKind = Objects.requireNonNull(errorKind, "errorKind must not be null");
    }

    public ErrorKind getErrorKind() {
        return errorKind;
    }

    public boolean isRetryable() {
        return errorKind.isRetryable();
    }
}
