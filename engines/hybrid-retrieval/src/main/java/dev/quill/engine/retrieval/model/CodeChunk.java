package dev.quill.engine.retrieval.model;

/**
 * Immutable AST-aware code chunk used for vector and lexical retrieval.
 *
 * @param chunkId     stable chunk identifier
 * @param filePath    repository-relative file path
 * @param symbolId    associated symbol identifier, or null for module-level chunks
 * @param startLine   1-based inclusive start line
 * @param endLine     1-based inclusive end line
 * @param tokenCount  estimated token count
 * @param contentHash SHA-256 content hash for embedding deduplication
 */
public record CodeChunk(
        String chunkId,
        String filePath,
        String symbolId,
        int startLine,
        int endLine,
        int tokenCount,
        String contentHash) {

    public CodeChunk {
        if (chunkId == null || chunkId.isBlank()) {
            throw new IllegalArgumentException("chunkId must not be blank");
        }
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        if (startLine < 1 || endLine < startLine) {
            throw new IllegalArgumentException("invalid line range: " + startLine + "-" + endLine);
        }
        if (tokenCount < 0) {
            throw new IllegalArgumentException("tokenCount must be >= 0");
        }
        if (contentHash == null || contentHash.isBlank()) {
            throw new IllegalArgumentException("contentHash must not be blank");
        }
    }
}
