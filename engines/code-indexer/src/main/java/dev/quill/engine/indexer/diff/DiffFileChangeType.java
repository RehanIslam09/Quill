package dev.quill.engine.indexer.diff;

/**
 * Deterministic classification of a file or tree entry changed in a PR diff.
 */
public enum DiffFileChangeType {
    ADDED,
    MODIFIED,
    DELETED,
    RENAMED,
    COPIED,
    TYPE_CHANGED,
    BINARY,
    MODE_CHANGED,
    UNSUPPORTED
}
