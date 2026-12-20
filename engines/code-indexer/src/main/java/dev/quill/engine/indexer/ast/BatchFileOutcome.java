package dev.quill.engine.indexer.ast;

/**
 * Orchestration and resource-limit outcome for a single file in a batch AST extraction.
 * Kept separate from {@link ParseStatus} so syntax outcomes remain distinct from batch limits.
 */
public enum BatchFileOutcome {
    PARSED,
    PARSED_WITH_ERRORS,
    SKIPPED_OVERSIZED,
    SKIPPED_DEPTH_LIMIT,
    SKIPPED_DECLARATION_LIMIT,
    TIMED_OUT,
    CANCELLED,
    FAILED
}
