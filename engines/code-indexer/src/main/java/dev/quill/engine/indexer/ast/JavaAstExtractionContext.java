package dev.quill.engine.indexer.ast;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable repository and chunk context passed to {@link JavaAstChunkConsumer}.
 */
public record JavaAstExtractionContext(
        UUID repositoryId,
        UUID repositoryVersionId,
        String commitSha,
        int chunkIndex,
        int totalChunks) {

    public JavaAstExtractionContext {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        if (commitSha == null || commitSha.isBlank()) {
            throw new IllegalArgumentException("commitSha must not be blank");
        }
        if (chunkIndex < 0) {
            throw new IllegalArgumentException("chunkIndex must be >= 0");
        }
        if (totalChunks < 1 || chunkIndex >= totalChunks) {
            throw new IllegalArgumentException("chunkIndex must be < totalChunks");
        }
    }
}
