package dev.quill.engine.retrieval.model;

import java.util.Set;

/**
 * Immutable retrieval request specifying query seeds and strict token budget.
 *
 * @param repositoryVersionId target repository version
 * @param queryText           natural-language or diff-derived query text
 * @param seedSymbolIds       changed or impacted symbol IDs for graph expansion
 * @param maxContextTokens    maximum token budget for assembled chunks
 */
public record RetrievalQuery(
        String repositoryVersionId,
        String queryText,
        Set<String> seedSymbolIds,
        int maxContextTokens) {

    public RetrievalQuery {
        if (repositoryVersionId == null || repositoryVersionId.isBlank()) {
            throw new IllegalArgumentException("repositoryVersionId must not be blank");
        }
        if (queryText == null || queryText.isBlank()) {
            throw new IllegalArgumentException("queryText must not be blank");
        }
        seedSymbolIds = seedSymbolIds == null ? Set.of() : Set.copyOf(seedSymbolIds);
        if (maxContextTokens < 1) {
            throw new IllegalArgumentException("maxContextTokens must be >= 1");
        }
    }
}
