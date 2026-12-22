package dev.quill.backend.api.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Version-scoped reference ledger DTO preserving resolved, unresolved, ambiguous, external, and
 * unsupported references with source span and diagnostic evidence.
 */
public record SymbolReferenceDto(
        UUID id,
        UUID repositoryVersionId,
        String direction,
        String referenceKey,
        String referenceKind,
        String resolutionStatus,
        String resolutionMethod,
        String attributionStatus,
        String provenance,
        UUID sourceFileId,
        String sourceFilePath,
        SymbolRefEndpointDto sourceSymbol,
        SymbolRefEndpointDto targetSymbol,
        String qualifier,
        String candidateTargetName,
        Integer arity,
        List<String> candidateTargetSymbolKeys,
        String externalFqn,
        String diagnosticCode,
        SourceSpanDto span,
        Instant createdAt) {

    public SymbolReferenceDto {
        candidateTargetSymbolKeys = List.copyOf(candidateTargetSymbolKeys);
    }
}
