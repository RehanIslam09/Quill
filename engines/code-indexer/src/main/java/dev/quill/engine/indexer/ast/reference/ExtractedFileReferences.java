package dev.quill.engine.indexer.ast.reference;

import dev.quill.engine.indexer.ast.ParseProvenance;
import java.util.List;
import java.util.Objects;

/**
 * Immutable collection of all syntactically extracted reference information from one Java file.
 */
public record ExtractedFileReferences(
        String filePath,
        String contentHash,
        ReferenceExtractionStatus status,
        String packageName,
        List<ImportDirective> imports,
        List<ReferenceCandidate> candidates,
        int syntaxErrorCount,
        String diagnosticSummary,
        ParseProvenance provenance) {

    public ExtractedFileReferences {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        imports = List.copyOf(Objects.requireNonNull(imports, "imports must not be null"));
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates must not be null"));
        if (syntaxErrorCount < 0) {
            throw new IllegalArgumentException("syntaxErrorCount must be >= 0");
        }
        Objects.requireNonNull(provenance, "provenance must not be null");
    }
}
