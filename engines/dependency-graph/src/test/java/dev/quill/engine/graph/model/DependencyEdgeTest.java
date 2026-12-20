package dev.quill.engine.graph.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class DependencyEdgeTest {

    @Test
    void shouldCreateValidDirectedEdge() {
        var edge = new DependencyEdge("sym-caller", "sym-callee", DependencyEdgeType.CALLS, 0.85);
        assertEquals("sym-caller", edge.sourceSymbolId());
        assertEquals("sym-callee", edge.targetSymbolId());
        assertEquals(DependencyEdgeType.CALLS, edge.edgeType());
        assertEquals(0.85, edge.weight());
    }

    @Test
    void shouldRejectSelfReferentialEdge() {
        assertThrows(IllegalArgumentException.class, () ->
                new DependencyEdge("sym-a", "sym-a", DependencyEdgeType.CALLS, 1.0));
    }

    @Test
    void shouldRejectOutOfBoundsWeight() {
        assertThrows(IllegalArgumentException.class, () ->
                new DependencyEdge("sym-a", "sym-b", DependencyEdgeType.IMPORTS, 0.0));
        assertThrows(IllegalArgumentException.class, () ->
                new DependencyEdge("sym-a", "sym-b", DependencyEdgeType.IMPORTS, 1.5));
    }
}
