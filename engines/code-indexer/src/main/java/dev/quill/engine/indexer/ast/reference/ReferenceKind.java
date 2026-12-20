package dev.quill.engine.indexer.ast.reference;

/**
 * Syntactic category of a reference candidate extracted from Java source code.
 *
 * <p>These kinds represent syntactic occurrences only; cross-file semantic resolution
 * (Phase 2E.2) maps resolved candidates to graph edge types.
 */
public enum ReferenceKind {
    IMPORT,
    EXTENDS,
    IMPLEMENTS,
    TYPE_REF,
    ANNOTATION,
    THROWS,
    CALL,
    CONSTRUCTOR_CALL,
    FIELD_ACCESS,
    METHOD_REF
}
