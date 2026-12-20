package dev.quill.engine.indexer.ast;

import java.util.Objects;

/**
 * Immutable input representing a single Java source file submitted for batch AST extraction.
 */
public record JavaSourceInput(
        String filePath,
        String contentHash,
        byte[] rawBytes) {

    public JavaSourceInput {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        Objects.requireNonNull(rawBytes, "rawBytes must not be null");
        rawBytes = rawBytes.clone();
    }

    @Override
    public byte[] rawBytes() {
        return rawBytes.clone();
    }

    public int byteLength() {
        return rawBytes.length;
    }
}
