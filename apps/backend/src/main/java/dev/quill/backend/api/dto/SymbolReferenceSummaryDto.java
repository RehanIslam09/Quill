package dev.quill.backend.api.dto;

import java.util.Map;
import java.util.UUID;

/**
 * Aggregated reference counts for a symbol grouped by resolution status, reference kind, and
 * resolution method, split by direction (outgoing vs incoming).
 */
public record SymbolReferenceSummaryDto(
        UUID repositoryVersionId,
        UUID symbolId,
        DirectionReferenceCounts outgoing,
        DirectionReferenceCounts incoming) {

    public record DirectionReferenceCounts(
            long total,
            Map<String, Long> byResolutionStatus,
            Map<String, Long> byReferenceKind,
            Map<String, Long> byResolutionMethod) {

        public DirectionReferenceCounts {
            byResolutionStatus = Map.copyOf(byResolutionStatus);
            byReferenceKind = Map.copyOf(byReferenceKind);
            byResolutionMethod = Map.copyOf(byResolutionMethod);
        }
    }
}
