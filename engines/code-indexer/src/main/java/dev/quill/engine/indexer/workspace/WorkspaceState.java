package dev.quill.engine.indexer.workspace;

/**
 * Lifecycle state of a managed local Git repository workspace.
 */
public enum WorkspaceState {
    CREATING,
    READY,
    IN_USE,
    FAILED,
    CLEANUP_PENDING
}
