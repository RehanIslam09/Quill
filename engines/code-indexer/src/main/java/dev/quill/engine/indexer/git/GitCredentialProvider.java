package dev.quill.engine.indexer.git;

import java.net.URI;
import java.util.Optional;
import java.util.UUID;

/**
 * Resolves short-lived credentials for remote Git repository operations without storing or logging secrets.
 */
public interface GitCredentialProvider {

    Optional<GitCredentials> resolveCredentials(UUID repositoryId, URI remoteUri);
}
