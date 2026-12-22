package dev.quill.engine.indexer.git.github;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Ephemeral GitHub App installation access token with masked {@code toString()}.
 */
public record GitHubInstallationToken(String token, Instant expiresAt) {

    public GitHubInstallationToken {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("token must not be blank");
        }
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    public boolean isExpiredOrExpiring(Instant referenceTime, Duration safetyMargin) {
        Objects.requireNonNull(referenceTime, "referenceTime must not be null");
        Objects.requireNonNull(safetyMargin, "safetyMargin must not be null");
        if (safetyMargin.isNegative()) {
            throw new IllegalArgumentException("safetyMargin must not be negative");
        }
        return !expiresAt.isAfter(referenceTime.plus(safetyMargin));
    }

    @Override
    public String toString() {
        return "GitHubInstallationToken[token=***, expiresAt=" + expiresAt + "]";
    }
}
