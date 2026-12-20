package dev.quill.engine.graph.resolution;

/**
 * Outcome status of deterministic cross-file reference resolution.
 */
public enum ResolutionStatus {
    RESOLVED,
    UNRESOLVED,
    AMBIGUOUS,
    EXTERNAL,
    UNSUPPORTED
}
