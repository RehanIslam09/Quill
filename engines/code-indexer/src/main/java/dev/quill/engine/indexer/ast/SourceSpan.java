package dev.quill.engine.indexer.ast;

/**
 * Immutable source span in original file coordinates.
 *
 * @param startLine   1-based inclusive start line
 * @param endLine     1-based inclusive end line
 * @param startColumn 0-based UTF-8 byte column within {@code startLine}
 * @param endColumn   0-based UTF-8 byte column within {@code endLine}
 * @param startByte   0-based inclusive byte offset in original file bytes
 * @param endByte     0-based exclusive byte offset in original file bytes
 */
public record SourceSpan(
        int startLine,
        int endLine,
        int startColumn,
        int endColumn,
        int startByte,
        int endByte) {

    public SourceSpan {
        if (startLine < 1) {
            throw new IllegalArgumentException("startLine must be >= 1");
        }
        if (endLine < startLine) {
            throw new IllegalArgumentException("endLine must be >= startLine");
        }
        if (startColumn < 0 || endColumn < 0) {
            throw new IllegalArgumentException("columns must be >= 0");
        }
        if (startByte < 0) {
            throw new IllegalArgumentException("startByte must be >= 0");
        }
        if (endByte < startByte) {
            throw new IllegalArgumentException("endByte must be >= startByte");
        }
    }
}
