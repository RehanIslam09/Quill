package dev.quill.engine.indexer.ast;

import java.util.List;
import java.util.Objects;

/**
 * Immutable syntactic extraction result for a single Java source file.
 */
public record ParsedJavaFile(
        String filePath,
        String contentHash,
        ParseStatus status,
        String packageName,
        List<ImportDeclaration> imports,
        List<ExtractedType> types,
        int syntaxErrorCount,
        String diagnosticSummary,
        ParseProvenance provenance) {

    public ParsedJavaFile {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        imports = List.copyOf(Objects.requireNonNull(imports, "imports must not be null"));
        types = List.copyOf(Objects.requireNonNull(types, "types must not be null"));
        if (syntaxErrorCount < 0) {
            throw new IllegalArgumentException("syntaxErrorCount must be >= 0");
        }
        Objects.requireNonNull(provenance, "provenance must not be null");
    }
}
