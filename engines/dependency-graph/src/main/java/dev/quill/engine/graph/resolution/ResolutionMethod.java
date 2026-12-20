package dev.quill.engine.graph.resolution;

/**
 * Deterministic mechanism used to resolve (or classify) a reference candidate.
 */
public enum ResolutionMethod {
    FULLY_QUALIFIED_NAME,
    ENCLOSING_TYPE,
    EXPLICIT_IMPORT,
    SAME_PACKAGE,
    WILDCARD_IMPORT,
    JAVA_LANG,
    STATIC_IMPORT,
    MEMBER_LOOKUP,
    INHERITANCE_LOOKUP,
    CONSTRUCTOR_LOOKUP,
    RECEIVER_FIELD_TYPE_LOOKUP,
    EXTERNAL_NAMESPACE,
    EXTERNAL_IMPORT,
    NONE
}
