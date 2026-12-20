package dev.quill.engine.graph.api;

import dev.quill.engine.graph.model.DependencyEdge;
import java.util.List;
import java.util.Set;

/**
 * Contract for reverse-dependency traversal and blast-radius analysis.
 */
public interface BlastRadiusAnalyzer {

    /**
     * Computes impacted dependency edges reachable via reverse traversal up to maxDepth hops.
     *
     * @param repositoryVersionId target repository version
     * @param changedSymbolIds    set of modified symbol identifiers
     * @param maxDepth            maximum traversal depth (>= 1)
     * @return ordered list of impacted edges
     */
    List<DependencyEdge> analyzeImpact(String repositoryVersionId, Set<String> changedSymbolIds, int maxDepth);
}
