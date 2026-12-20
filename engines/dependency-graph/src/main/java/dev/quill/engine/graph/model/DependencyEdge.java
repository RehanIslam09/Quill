package dev.quill.engine.graph.model;

import java.util.Objects;

/**
 * Immutable directed dependency edge between two symbols.
 *
 * @param sourceSymbolId dependent symbol identifier
 * @param targetSymbolId target symbol identifier
 * @param edgeType       relationship type
 * @param weight         relative edge weight in (0, 1]
 */
public record DependencyEdge(
        String sourceSymbolId,
        String targetSymbolId,
        DependencyEdgeType edgeType,
        double weight) {

    public DependencyEdge {
        if (sourceSymbolId == null || sourceSymbolId.isBlank()) {
            throw new IllegalArgumentException("sourceSymbolId must not be blank");
        }
        if (targetSymbolId == null || targetSymbolId.isBlank()) {
            throw new IllegalArgumentException("targetSymbolId must not be blank");
        }
        if (sourceSymbolId.equals(targetSymbolId)) {
            throw new IllegalArgumentException("self-referential dependency edges are not permitted");
        }
        Objects.requireNonNull(edgeType, "edgeType must not be null");
        if (weight <= 0.0 || weight > 1.0) {
            throw new IllegalArgumentException("weight must be in (0.0, 1.0]");
        }
    }
}
