package dev.quill.engine.indexer.ast;

/**
 * Outcome status of parsing a single Java source file.
 */
public enum ParseStatus {
    PARSED,
    PARSED_WITH_ERRORS,
    SKIPPED_RESOURCE_LIMIT,
    FAILED
}
