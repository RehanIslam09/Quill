package dev.quill.engine.indexer.diff;

/**
 * Strategy used to resolve the three-dot merge base between base and head commits.
 */
public enum MergeBaseStrategy {
    IDENTICAL_COMMIT,
    SINGLE_LCA,
    RECURSIVE_VIRTUAL_BASE
}
