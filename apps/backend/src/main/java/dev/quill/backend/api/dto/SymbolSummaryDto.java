package dev.quill.backend.api.dto;

import java.util.List;
import java.util.UUID;

/**
 * Read-only summary of a version-scoped symbol declaration preserving overload identity via
 * {@code symbolKey} and {@code canonicalSignature}.
 */
public record SymbolSummaryDto(
        UUID id,
        UUID repositoryVersionId,
        UUID fileId,
        String filePath,
        UUID parentSymbolId,
        String parentQualifiedName,
        String symbolKey,
        String qualifiedName,
        String simpleName,
        String canonicalSignature,
        String kind,
        String visibility,
        List<String> modifiers,
        SourceSpanDto span,
        boolean isTest,
        String extractionStatus) {

    public SymbolSummaryDto {
        modifiers = List.copyOf(modifiers);
    }
}
