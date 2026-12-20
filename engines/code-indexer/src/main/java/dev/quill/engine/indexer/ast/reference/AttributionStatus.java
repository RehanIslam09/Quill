package dev.quill.engine.indexer.ast.reference;

/**
 * Describes how a {@link ReferenceCandidate} was attributed to an enclosing declaration.
 */
public enum AttributionStatus {
    /**
     * Attributed to an enclosing declaration using {@code quill-java-sym-v1} identity.
     */
    ATTRIBUTED,

    /**
     * File-level construct (such as package or import declarations) with no enclosing symbol.
     */
    FILE_LEVEL,

    /**
     * Reference inside a static or instance initializer block, which has no Phase 2D symbol key.
     */
    UNATTRIBUTED_INITIALIZER,

    /**
     * Enclosing declaration could not be reliably identified due to syntax errors.
     */
    UNATTRIBUTED_SYNTAX_ERROR,

    /**
     * Reference occurred in another syntactic context without a mappable enclosing symbol.
     */
    UNATTRIBUTED_OTHER
}
