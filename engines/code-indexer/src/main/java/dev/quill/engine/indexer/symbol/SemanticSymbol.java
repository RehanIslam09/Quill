package dev.quill.engine.indexer.symbol;

import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.ParseProvenance;
import dev.quill.engine.indexer.ast.ParseStatus;
import java.util.List;
import java.util.Objects;

/**
 * Immutable semantic symbol representation mapped from syntactic AST declarations,
 * carrying a deterministic versioned {@link #symbolKey()} independent of line numbers.
 */
public record SemanticSymbol(
        String symbolKey,
        String identityVersion,
        String parentSymbolKey,
        String filePath,
        String qualifiedName,
        String simpleName,
        JavaDeclarationKind kind,
        String canonicalSignature,
        String visibility,
        List<String> modifiers,
        List<String> annotations,
        List<String> typeParameters,
        String returnType,
        List<String> extendsTypes,
        List<String> implementsTypes,
        List<String> throwsTypes,
        int startLine,
        int endLine,
        int startByte,
        int endByte,
        ParseStatus extractionStatus,
        ParseProvenance provenance) {

    public SemanticSymbol {
        if (symbolKey == null || symbolKey.isBlank()) {
            throw new IllegalArgumentException("symbolKey must not be blank");
        }
        if (identityVersion == null || identityVersion.isBlank()) {
            throw new IllegalArgumentException("identityVersion must not be blank");
        }
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("qualifiedName must not be blank");
        }
        if (simpleName == null || simpleName.isBlank()) {
            throw new IllegalArgumentException("simpleName must not be blank");
        }
        Objects.requireNonNull(kind, "kind must not be null");
        modifiers = List.copyOf(Objects.requireNonNull(modifiers, "modifiers must not be null"));
        annotations = List.copyOf(Objects.requireNonNull(annotations, "annotations must not be null"));
        typeParameters = List.copyOf(Objects.requireNonNull(typeParameters, "typeParameters must not be null"));
        extendsTypes = List.copyOf(Objects.requireNonNull(extendsTypes, "extendsTypes must not be null"));
        implementsTypes = List.copyOf(Objects.requireNonNull(implementsTypes, "implementsTypes must not be null"));
        throwsTypes = List.copyOf(Objects.requireNonNull(throwsTypes, "throwsTypes must not be null"));
        if (startLine < 1 || endLine < startLine) {
            throw new IllegalArgumentException("Invalid line span");
        }
        if (startByte < 0 || endByte < startByte) {
            throw new IllegalArgumentException("Invalid byte span");
        }
        Objects.requireNonNull(extractionStatus, "extractionStatus must not be null");
        Objects.requireNonNull(provenance, "provenance must not be null");
    }
}
