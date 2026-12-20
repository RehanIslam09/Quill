package dev.quill.engine.indexer.ast;

import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;

/**
 * Immutable per-file result from bounded batch Java AST extraction.
 */
public record BatchFileResult(
        String filePath,
        BatchFileOutcome outcome,
        ParsedJavaFile parsedFile,
        ParseStatus parseStatus,
        long durationMillis,
        String errorCategory,
        String diagnosticMessage,
        ExtractedFileReferences extractedReferences) {

    public BatchFileResult(
            String filePath,
            BatchFileOutcome outcome,
            ParsedJavaFile parsedFile,
            ParseStatus parseStatus,
            long durationMillis,
            String errorCategory,
            String diagnosticMessage) {
        this(filePath, outcome, parsedFile, parseStatus, durationMillis, errorCategory, diagnosticMessage, null);
    }

    public BatchFileResult {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        if (outcome == null) {
            throw new IllegalArgumentException("outcome must not be null");
        }
        if (durationMillis < 0) {
            throw new IllegalArgumentException("durationMillis must be >= 0");
        }
    }
}
