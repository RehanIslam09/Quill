package dev.quill.engine.indexer.discovery;

/**
 * Explicit reason why a file was excluded or skipped during discovery.
 */
public enum ExclusionReason {
    NONE,
    GIT_INTERNAL,
    GIT_IGNORED,
    QUILL_DEFAULT_EXCLUSION,
    USER_CONFIGURED_EXCLUSION,
    OVERSIZED_FILE,
    BINARY_FILE,
    GENERATED_FILE,
    VENDORED_FILE,
    UNREADABLE_FILE,
    SYMLINK_OUTSIDE_WORKSPACE
}
