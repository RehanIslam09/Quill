package dev.quill.engine.indexer.ast;

import java.util.List;
import java.util.Objects;

/**
 * Immutable representation of a Java method or constructor declaration.
 *
 * <p>Convention: constructors have {@code constructor = true}, {@code name} equal to the
 * declared constructor identifier, and {@code returnType = null}.
 */
public record ExtractedMethod(
        String name,
        boolean constructor,
        String returnType,
        List<String> typeParameters,
        List<ExtractedParameter> parameters,
        List<String> throwsTypes,
        List<String> modifiers,
        List<String> annotations,
        SourceSpan span) {

    public ExtractedMethod {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (constructor && returnType != null) {
            throw new IllegalArgumentException("constructor returnType must be null");
        }
        if (!constructor && (returnType == null || returnType.isBlank())) {
            throw new IllegalArgumentException("method returnType must not be blank");
        }
        typeParameters = List.copyOf(Objects.requireNonNull(typeParameters, "typeParameters must not be null"));
        parameters = List.copyOf(Objects.requireNonNull(parameters, "parameters must not be null"));
        throwsTypes = List.copyOf(Objects.requireNonNull(throwsTypes, "throwsTypes must not be null"));
        modifiers = List.copyOf(Objects.requireNonNull(modifiers, "modifiers must not be null"));
        annotations = List.copyOf(Objects.requireNonNull(annotations, "annotations must not be null"));
        Objects.requireNonNull(span, "span must not be null");
    }
}
