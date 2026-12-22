package dev.quill.workers.discovery;

import dev.quill.engine.indexer.discovery.RepositoryInventory;
import java.util.UUID;

/**
 * Clean Phase 2B handoff contract for Phase 2C AST/SCIP symbol extraction.
 */
public record FileDiscoveryResult(
        UUID repositoryId,
        UUID repositoryVersionId,
        String commitSha,
        RepositoryInventory inventory,
        boolean reused,
        String versionIndexStatus) {

    public FileDiscoveryResult(
            UUID repositoryId,
            UUID repositoryVersionId,
            String commitSha,
            RepositoryInventory inventory) {
        this(repositoryId, repositoryVersionId, commitSha, inventory, false, "INDEXING");
    }
}
