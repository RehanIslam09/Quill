package dev.quill.engine.indexer.discovery;

/**
 * High-level semantic role of a discovered repository file, distinct from its syntax/language.
 */
public enum FileCategory {
    SOURCE_CODE,
    TEST_CODE,
    CONFIGURATION,
    DOCUMENTATION,
    BUILD_CONFIGURATION,
    INFRASTRUCTURE,
    ASSET,
    BINARY,
    UNKNOWN
}
