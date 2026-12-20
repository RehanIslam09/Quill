package dev.quill.workers.ast;

import dev.quill.engine.indexer.ast.JavaParseLimits;
import java.util.Objects;

/**
 * Immutable configuration for worker-side Java AST extraction orchestration.
 */
public record JavaAstExtractionConfig(
        int chunkSize,
        JavaParseLimits parseLimits) {

    public static final int DEFAULT_CHUNK_SIZE = 100;

    public JavaAstExtractionConfig {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be > 0");
        }
        Objects.requireNonNull(parseLimits, "parseLimits must not be null");
    }

    public static JavaAstExtractionConfig defaults() {
        return new JavaAstExtractionConfig(DEFAULT_CHUNK_SIZE, JavaParseLimits.defaults());
    }
}
