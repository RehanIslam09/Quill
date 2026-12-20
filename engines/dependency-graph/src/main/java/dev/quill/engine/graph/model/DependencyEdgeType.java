package dev.quill.engine.graph.model;

/**
 * Directed relationship types between code symbols in the dependency graph.
 */
public enum DependencyEdgeType {
    CALLS,
    EXTENDS,
    IMPLEMENTS,
    IMPORTS,
    TESTS,
    DEPENDS_ON
}
