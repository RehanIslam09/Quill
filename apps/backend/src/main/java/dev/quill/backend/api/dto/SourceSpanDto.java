package dev.quill.backend.api.dto;

/**
 * Source location span persisted for symbols and symbol references.
 * Byte and column fields are nullable when not recorded for a given entity type.
 */
public record SourceSpanDto(
        int startLine,
        int endLine,
        Integer startByte,
        Integer endByte,
        Integer startColumn,
        Integer endColumn) {
}
