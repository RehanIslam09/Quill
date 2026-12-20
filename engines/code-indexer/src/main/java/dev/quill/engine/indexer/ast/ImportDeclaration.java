package dev.quill.engine.indexer.ast;

import java.util.Objects;

/**
 * Immutable representation of a Java {@code import} declaration.
 */
public record ImportDeclaration(
        String target,
        boolean isStatic,
        boolean isWildcard,
        SourceSpan span) {

    public ImportDeclaration {
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("target must not be blank");
        }
        Objects.requireNonNull(span, "span must not be null");
    }
}
