package dev.quill.backend.api.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only repository detail DTO aggregated from persisted repository and latest snapshot records.
 */
public record RepositoryDetailDto(
        UUID id,
        String owner,
        String name,
        String fullName,
        boolean isPrivate,
        String defaultBranch,
        String primaryLanguage,
        String repositoryStatus,
        String latestIndexStatus,
        UUID latestVersionId,
        String latestCommitSha,
        Instant lastIndexedAt,
        long fileCount,
        long javaFileCount,
        long symbolCount,
        long referenceCount,
        long resolvedReferenceCount,
        long unresolvedReferenceCount,
        long ambiguousReferenceCount,
        long externalReferenceCount,
        long unsupportedReferenceCount,
        long edgeCount) {
}
