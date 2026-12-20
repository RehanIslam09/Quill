package dev.quill.engine.indexer.ast;

import java.util.List;
import java.util.Objects;

/**
 * Immutable representation of a Java method or constructor parameter.
 */
public record ExtractedParameter(
        String name,
        String declaredType,
        boolean varargs,
        List<String> annotations) {

    public ExtractedParameter {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (declaredType == null || declaredType.isBlank()) {
            throw new IllegalArgumentException("declaredType must not be blank");
        }
        annotations = List.copyOf(Objects.requireNonNull(annotations, "annotations must not be null"));
    }
}
