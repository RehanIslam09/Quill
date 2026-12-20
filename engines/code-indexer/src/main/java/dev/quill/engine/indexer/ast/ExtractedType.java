package dev.quill.engine.indexer.ast;

import java.util.List;
import java.util.Objects;

/**
 * Immutable representation of a Java type declaration (class, interface, enum, record, or annotation).
 */
public record ExtractedType(
        JavaDeclarationKind kind,
        String simpleName,
        String syntacticQualifiedName,
        String parentSyntacticQualifiedName,
        List<String> typeParameters,
        List<String> extendsTypes,
        List<String> implementsTypes,
        List<String> modifiers,
        List<String> annotations,
        List<ExtractedField> fields,
        List<ExtractedMethod> methods,
        List<ExtractedType> nestedTypes,
        SourceSpan span) {

    public ExtractedType {
        Objects.requireNonNull(kind, "kind must not be null");
        if (simpleName == null || simpleName.isBlank()) {
            throw new IllegalArgumentException("simpleName must not be blank");
        }
        if (syntacticQualifiedName == null || syntacticQualifiedName.isBlank()) {
            throw new IllegalArgumentException("syntacticQualifiedName must not be blank");
        }
        typeParameters = List.copyOf(Objects.requireNonNull(typeParameters, "typeParameters must not be null"));
        extendsTypes = List.copyOf(Objects.requireNonNull(extendsTypes, "extendsTypes must not be null"));
        implementsTypes = List.copyOf(Objects.requireNonNull(implementsTypes, "implementsTypes must not be null"));
        modifiers = List.copyOf(Objects.requireNonNull(modifiers, "modifiers must not be null"));
        annotations = List.copyOf(Objects.requireNonNull(annotations, "annotations must not be null"));
        fields = List.copyOf(Objects.requireNonNull(fields, "fields must not be null"));
        methods = List.copyOf(Objects.requireNonNull(methods, "methods must not be null"));
        nestedTypes = List.copyOf(Objects.requireNonNull(nestedTypes, "nestedTypes must not be null"));
        Objects.requireNonNull(span, "span must not be null");
    }
}
