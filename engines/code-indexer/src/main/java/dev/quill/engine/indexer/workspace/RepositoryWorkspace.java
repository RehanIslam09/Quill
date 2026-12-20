package dev.quill.engine.indexer.workspace;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

/**
 * Metadata handle representing a managed repository workspace on disk.
 *
 * @param repositoryId      Quill repository UUID
 * @param workspaceDirectory local filesystem path strictly contained under workspace root
 * @param remoteUri         validated remote repository URI
 * @param currentHeadSha    currently checked-out 40-char commit SHA, or null if not yet checked out
 * @param state             workspace lifecycle state
 * @param acquiredAt        timestamp when workspace was initially created
 * @param lastUsedAt        timestamp when workspace was most recently used
 * @param reused            true if an existing valid workspace was reused rather than freshly cloned
 */
public record RepositoryWorkspace(
        UUID repositoryId,
        Path workspaceDirectory,
        URI remoteUri,
        String currentHeadSha,
        WorkspaceState state,
        Instant acquiredAt,
        Instant lastUsedAt,
        boolean reused) {
}
