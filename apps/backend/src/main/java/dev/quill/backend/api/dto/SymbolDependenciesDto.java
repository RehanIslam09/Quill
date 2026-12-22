package dev.quill.backend.api.dto;

import java.util.List;
import java.util.UUID;

/**
 * Direct 1-hop persisted dependency neighborhood from {@code dependency_edges} for a focus symbol,
 * paired with supporting {@code symbol_references} spans.
 */
public record SymbolDependenciesDto(
        UUID repositoryVersionId,
        UUID symbolId,
        SymbolRefEndpointDto focusSymbol,
        int limitPerDirection,
        boolean outgoingTruncated,
        boolean incomingTruncated,
        List<SymbolDependencyEdgeDto> outgoing,
        List<SymbolDependencyEdgeDto> incoming) {

    public SymbolDependenciesDto {
        outgoing = List.copyOf(outgoing);
        incoming = List.copyOf(incoming);
    }

    public record SymbolDependencyEdgeDto(
            UUID id,
            String edgeType,
            String provenance,
            double confidence,
            double weight,
            SymbolRefEndpointDto sourceSymbol,
            SymbolRefEndpointDto targetSymbol,
            List<EdgeEvidenceSpanDto> evidenceSpans) {

        public SymbolDependencyEdgeDto {
            evidenceSpans = List.copyOf(evidenceSpans);
        }
    }

    public record EdgeEvidenceSpanDto(
            UUID referenceId,
            String referenceKind,
            String resolutionMethod,
            String sourceFilePath,
            int startLine,
            int endLine,
            int startColumn,
            int endColumn,
            String candidateTargetName) {
    }
}
