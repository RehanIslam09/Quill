package dev.quill.backend.api.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only summary of a persisted pull request and its latest revision/job status.
 */
public record PullRequestSummaryDto(
        UUID id,
        UUID repositoryId,
        String repositoryFullName,
        int githubPrNumber,
        String title,
        String author,
        String baseBranch,
        String headBranch,
        String state,
        String latestAnalysisStatus,
        long findingsCount,
        Instant updatedAt) {
}
