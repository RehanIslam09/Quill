package dev.quill.backend.api.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only repository summary DTO aggregated from the repository's latest
 * {@code repository_versions} snapshot without mixing historical versions.
 */
public record RepositorySummaryDto(
        UUID id,
        String fullName,
        String owner,
        String name,
        String defaultBranch,
        String primaryLanguage,
        String repositoryStatus,
        UUID latestVersionId,
        String latestCommitSha,
        String latestIndexStatus,
        Instant lastIndexedAt,
        long fileCount,
        long javaFileCount,
        long symbolCount,
        long referenceCount,
        long resolvedReferenceCount,
        long unresolvedReferenceCount,
        long ambiguousReferenceCount,
        long externalReferenceCount,
        long unsupportedReferenceCount) {
}
