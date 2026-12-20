package dev.quill.engine.indexer.ast.reference;

/**
 * Outcome status of syntactic reference extraction for a single Java source file.
 */
public enum ReferenceExtractionStatus {
    EXTRACTED,
    EXTRACTED_WITH_ERRORS,
    SKIPPED_RESOURCE_LIMIT,
    FAILED
}
