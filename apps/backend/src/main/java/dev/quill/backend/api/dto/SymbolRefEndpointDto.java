package dev.quill.backend.api.dto;

import java.util.UUID;

/**
 * Compact symbol identity and source-location projection used as source or target endpoints on
 * references and dependency edges.
 */
public record SymbolRefEndpointDto(
        UUID id,
        String symbolKey,
        String qualifiedName,
        String simpleName,
        String canonicalSignature,
        String kind,
        UUID fileId,
        String filePath,
        int startLine,
        int endLine) {
}
