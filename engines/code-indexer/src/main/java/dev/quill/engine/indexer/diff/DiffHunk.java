package dev.quill.engine.indexer.diff;

import java.util.Objects;

/**
 * Bounded unified-diff hunk with exact 1-based line coordinates and EOF-newline metadata.
 */
public record DiffHunk(
        int hunkIndex,
        String hunkKey,
        int oldStartLine,
        int oldLineCount,
        int newStartLine,
        int newLineCount,
        String hunkHeader,
        String patchExcerpt,
        int patchBytes,
        boolean oldMissingNewlineAtEof,
        boolean newMissingNewlineAtEof,
        boolean truncated,
        String truncationReason) {

    public DiffHunk {
        if (hunkIndex < 0) {
            throw new IllegalArgumentException("hunkIndex must be >= 0");
        }
        if (hunkKey == null || hunkKey.isBlank()) {
            throw new IllegalArgumentException("hunkKey must not be blank");
        }
        if (oldStartLine < 0 || oldLineCount < 0 || newStartLine < 0 || newLineCount < 0) {
            throw new IllegalArgumentException("Hunk line coordinates must be >= 0");
        }
        Objects.requireNonNull(hunkHeader, "hunkHeader must not be null");
        Objects.requireNonNull(patchExcerpt, "patchExcerpt must not be null");
        if (patchBytes < 0) {
            throw new IllegalArgumentException("patchBytes must be >= 0");
        }
    }
}
