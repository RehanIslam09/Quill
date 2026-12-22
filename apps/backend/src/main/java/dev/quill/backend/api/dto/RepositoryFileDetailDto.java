package dev.quill.backend.api.dto;

import java.util.List;
import java.util.Map;

/**
 * Read-only file detail view containing persisted metadata, symbol declarations in source order,
 * and reference status breakdown for the file.
 */
public record RepositoryFileDetailDto(
        RepositoryFileDto file,
        Map<String, Long> referenceStatusCounts,
        List<SymbolSummaryDto> symbols) {

    public RepositoryFileDetailDto {
        referenceStatusCounts = Map.copyOf(referenceStatusCounts);
        symbols = List.copyOf(symbols);
    }
}
