package dev.quill.backend.api.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Read-only pull request detail DTO built strictly from persisted PostgreSQL records.
 */
public record PullRequestDetailDto(
        PullRequestSummaryDto pullRequest,
        RevisionInfo revision,
        AnalysisJobInfo analysisJob,
        RepositorySnapshotInfo repositorySnapshot,
        List<ReviewFindingInfo> findings) {

    public PullRequestDetailDto {
        findings = List.copyOf(findings);
    }

    public record RevisionInfo(
            UUID id,
            int revisionNumber,
            String baseSha,
            String headSha,
            Instant createdAt) {
    }

    public record AnalysisJobInfo(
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

    public record RepositorySnapshotInfo(
            UUID repositoryVersionId,
            String commitSha,
            String indexStatus,
            long fileCount,
            long symbolCount,
            long referenceCount,
            long resolvedReferenceCount,
            long unresolvedReferenceCount,
            long ambiguousReferenceCount) {
    }

    public record ReviewFindingInfo(
            UUID id,
            String severity,
            String source,
            String category,
            String filePath,
            int startLine,
            int endLine,
            String title,
            String explanation,
            String suggestedFix,
            Double confidence) {
    }
}
