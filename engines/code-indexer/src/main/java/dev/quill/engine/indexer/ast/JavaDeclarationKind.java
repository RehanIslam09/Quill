package dev.quill.engine.indexer.ast;

/**
 * Syntactic Java declaration kind extracted by Phase 2C AST parsing.
 * Annotation declarations ({@code @interface}) remain distinct from {@link #INTERFACE}.
 */
public enum JavaDeclarationKind {
    CLASS,
    INTERFACE,
    ENUM,
    RECORD,
    ANNOTATION,
    METHOD,
    CONSTRUCTOR,
    FIELD
}
