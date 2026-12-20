package dev.quill.workers.ingestion;

import java.util.UUID;

/**
 * Clean Phase 2A handoff contract passed to Phase 2B code indexing.
 * Intentionally omits raw local filesystem paths.
 */
public record RepositoryIngestionResult(
        UUID repositoryId,
        UUID pullRequestRevisionId,
        String baseSha,
        String headSha,
        boolean workspaceReused) {
}
