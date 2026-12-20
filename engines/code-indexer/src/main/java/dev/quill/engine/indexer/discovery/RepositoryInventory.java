package dev.quill.engine.indexer.discovery;

import java.util.List;
import java.util.UUID;

/**
 * Deterministic repository file inventory produced by Phase 2B discovery.
 */
public record RepositoryInventory(
        UUID repositoryId,
        String commitSha,
        List<DiscoveredFile> files,
        int totalDiscovered,
        int indexableCount,
        int excludedCount,
        long durationMs) {

    public RepositoryInventory {
        files = files == null ? List.of() : List.copyOf(files);
    }
}
