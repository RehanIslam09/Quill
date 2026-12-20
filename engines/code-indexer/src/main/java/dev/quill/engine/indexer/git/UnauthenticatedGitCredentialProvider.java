package dev.quill.engine.indexer.git;

import java.net.URI;
import java.util.Optional;
import java.util.UUID;

/**
 * Default Phase 2A credential provider for public repositories.
 * Private repositories fail safely with AUTHENTICATION_FAILED until GitHub App token minting is wired.
 */
public class UnauthenticatedGitCredentialProvider implements GitCredentialProvider {

    @Override
    public Optional<GitCredentials> resolveCredentials(UUID repositoryId, URI remoteUri) {
        return Optional.empty();
    }
}
