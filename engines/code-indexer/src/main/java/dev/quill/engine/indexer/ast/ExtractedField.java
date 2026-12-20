package dev.quill.engine.indexer.ast;

import java.util.List;
import java.util.Objects;

/**
 * Immutable representation of a Java field declarator directly declared in a type.
 */
public record ExtractedField(
        String name,
        String declaredType,
        List<String> modifiers,
        List<String> annotations,
        SourceSpan span) {

    public ExtractedField {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (declaredType == null || declaredType.isBlank()) {
            throw new IllegalArgumentException("declaredType must not be blank");
        }
        modifiers = List.copyOf(Objects.requireNonNull(modifiers, "modifiers must not be null"));
        annotations = List.copyOf(Objects.requireNonNull(annotations, "annotations must not be null"));
        Objects.requireNonNull(span, "span must not be null");
    }
}
