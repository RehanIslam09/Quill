package dev.quill.engine.indexer.diff;

import java.util.List;
import java.util.Objects;

/**
 * Immutable representation of a single file or tree entry changed between merge-base and head commits.
 */
public record DiffFileChange(
        int fileIndex,
        String filePath,
        String previousPath,
        DiffFileChangeType changeType,
        String language,
        String oldFileMode,
        String newFileMode,
        String oldBlobSha,
        String newBlobSha,
        Integer renameScore,
        boolean binary,
        boolean unsupported,
        String unsupportedReason,
        int additions,
        int deletions,
        int patchBytes,
        boolean hunksTruncated,
        List<DiffHunk> hunks) {

    public DiffFileChange {
        if (fileIndex < 0) {
            throw new IllegalArgumentException("fileIndex must be >= 0");
        }
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        Objects.requireNonNull(changeType, "changeType must not be null");
        if (additions < 0 || deletions < 0 || patchBytes < 0) {
            throw new IllegalArgumentException("Line/byte counts must be >= 0");
        }
        if (renameScore != null && (renameScore < 0 || renameScore > 100)) {
            throw new IllegalArgumentException("renameScore must be between 0 and 100");
        }
        hunks = hunks == null ? List.of() : List.copyOf(hunks);
    }
}
