package dev.quill.engine.indexer.diff;

import java.util.List;
import java.util.Objects;

/**
 * Deterministic bounded result of a three-dot ({@code mergeBaseSha -> headSha}) PR diff.
 */
public record ThreeDotDiffResult(
        String baseSha,
        String headSha,
        String mergeBaseSha,
        int mergeBaseCount,
        MergeBaseStrategy mergeBaseStrategy,
        String algorithmVersion,
        boolean partial,
        String truncationReason,
        int totalFilesDiscovered,
        int filesChangedCount,
        int totalAdditions,
        int totalDeletions,
        int totalHunks,
        long totalPatchBytes,
        int binaryFileCount,
        int unsupportedFileCount,
        long durationMillis,
        long renameDetectionMillis,
        List<DiffFileChange> files) {

    public static final String ALGORITHM_VERSION = "jgit-histogram-v1";

    public ThreeDotDiffResult {
        Objects.requireNonNull(baseSha, "baseSha must not be null");
        Objects.requireNonNull(headSha, "headSha must not be null");
        Objects.requireNonNull(mergeBaseSha, "mergeBaseSha must not be null");
        if (mergeBaseCount < 1) {
            throw new IllegalArgumentException("mergeBaseCount must be >= 1");
        }
        Objects.requireNonNull(mergeBaseStrategy, "mergeBaseStrategy must not be null");
        if (algorithmVersion == null || algorithmVersion.isBlank()) {
            throw new IllegalArgumentException("algorithmVersion must not be blank");
        }
        if (totalFilesDiscovered < 0 || filesChangedCount < 0
                || totalAdditions < 0 || totalDeletions < 0
                || totalHunks < 0 || totalPatchBytes < 0L
                || binaryFileCount < 0 || unsupportedFileCount < 0) {
            throw new IllegalArgumentException("Aggregate counts must be >= 0");
        }
        files = files == null ? List.of() : List.copyOf(files);
    }
}
