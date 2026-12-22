package dev.quill.backend.api.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only persisted file metadata scoped to a specific {@code repository_version_id}.
 */
public record RepositoryFileDto(
        UUID id,
        UUID repositoryVersionId,
        String filePath,
        String previousPath,
        String language,
        String contentHash,
        int lineCount,
        boolean isTest,
        Instant createdAt,
        long symbolCount,
        long referenceCount) {
}
