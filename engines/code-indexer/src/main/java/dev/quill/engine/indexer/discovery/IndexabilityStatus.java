package dev.quill.engine.indexer.discovery;

/**
 * Indexability disposition for downstream AST/SCIP/chunking stages.
 */
public enum IndexabilityStatus {
    INDEXABLE,
    EXCLUDED,
    SKIPPED_UNREADABLE
}
