package dev.quill.backend.api.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only repository version snapshot summary with latest associated indexing job state.
 */
public record RepositoryVersionDto(
        UUID id,
        UUID repositoryId,
        String commitSha,
        String indexStatus,
        Instant createdAt,
        Instant indexedAt,
        long fileCount,
        long javaFileCount,
        long symbolCount,
        long referenceCount,
        long edgeCount,
        VersionAnalysisJobInfo latestJob) {

    public record VersionAnalysisJobInfo(
            UUID id,
            String jobType,
            String status,
            int attemptCount,
            int maxAttempts,
            String errorMessage,
            Instant startedAt,
            Instant completedAt,
            Instant createdAt) {
    }
}
