package dev.quill.engine.indexer.git.github;

import java.util.List;

/**
 * Mints GitHub App RS256 JWTs and short-lived installation access tokens.
 */
public interface GitHubInstallationTokenClient {

    boolean isConfigured();

    List<String> missingConfiguration();

    String createAppJwt();

    GitHubInstallationToken createInstallationAccessToken(long installationId);
}
