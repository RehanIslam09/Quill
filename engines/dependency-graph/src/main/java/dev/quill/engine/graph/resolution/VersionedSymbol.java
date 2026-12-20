package dev.quill.engine.graph.resolution;

import dev.quill.engine.indexer.symbol.SemanticSymbol;
import java.util.Objects;

/**
 * Pairs a {@link SemanticSymbol} with its owning repository and repository version identifiers
 * so {@link VersionSymbolIndex} can enforce strict single-repository, single-version isolation.
 */
public record VersionedSymbol(
        String repositoryId,
        String repositoryVersionId,
        SemanticSymbol symbol) {

    public VersionedSymbol {
        if (repositoryId == null || repositoryId.isBlank()) {
            throw new IllegalArgumentException("repositoryId must not be blank");
        }
        if (repositoryVersionId == null || repositoryVersionId.isBlank()) {
            throw new IllegalArgumentException("repositoryVersionId must not be blank");
        }
        Objects.requireNonNull(symbol, "symbol must not be null");
    }
}
