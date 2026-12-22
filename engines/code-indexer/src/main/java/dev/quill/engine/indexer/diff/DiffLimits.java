package dev.quill.engine.indexer.diff;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Configurable resource and safety limits for bounded three-dot PR diff computation.
 */
public record DiffLimits(
        int maxChangedFiles,
        int maxRawDiffEntries,
        long maxTotalDiffBytes,
        int maxBlobBytesForDiff,
        int maxPerFilePatchBytes,
        int maxHunksPerFile,
        int maxLinesPerHunk,
        int renameLimit,
        int contextLines,
        Duration maxProcessingDuration,
        int persistenceBatchSize) {

    public static final int DEFAULT_MAX_CHANGED_FILES = 500;
    public static final int DEFAULT_MAX_RAW_DIFF_ENTRIES = 2_000;
    public static final long DEFAULT_MAX_TOTAL_DIFF_BYTES = 5_242_880L;
    public static final int DEFAULT_MAX_BLOB_BYTES_FOR_DIFF = 1_048_576;
    public static final int DEFAULT_MAX_PER_FILE_PATCH_BYTES = 262_144;
    public static final int DEFAULT_MAX_HUNKS_PER_FILE = 200;
    public static final int DEFAULT_MAX_LINES_PER_HUNK = 500;
    public static final int DEFAULT_RENAME_LIMIT = 1_000;
    public static final int DEFAULT_CONTEXT_LINES = 3;
    public static final Duration DEFAULT_MAX_PROCESSING_DURATION = Duration.ofSeconds(30);
    public static final int DEFAULT_PERSISTENCE_BATCH_SIZE = 200;

    public DiffLimits {
        if (maxChangedFiles < 1) {
            throw new IllegalArgumentException("maxChangedFiles must be >= 1");
        }
        if (maxRawDiffEntries < maxChangedFiles) {
            throw new IllegalArgumentException("maxRawDiffEntries must be >= maxChangedFiles");
        }
        if (maxTotalDiffBytes < 1L) {
            throw new IllegalArgumentException("maxTotalDiffBytes must be >= 1");
        }
        if (maxBlobBytesForDiff < 1) {
            throw new IllegalArgumentException("maxBlobBytesForDiff must be >= 1");
        }
        if (maxPerFilePatchBytes < 1) {
            throw new IllegalArgumentException("maxPerFilePatchBytes must be >= 1");
        }
        if (maxHunksPerFile < 1) {
            throw new IllegalArgumentException("maxHunksPerFile must be >= 1");
        }
        if (maxLinesPerHunk < 1) {
            throw new IllegalArgumentException("maxLinesPerHunk must be >= 1");
        }
        if (renameLimit < 0) {
            throw new IllegalArgumentException("renameLimit must be >= 0");
        }
        if (contextLines < 0) {
            throw new IllegalArgumentException("contextLines must be >= 0");
        }
        Objects.requireNonNull(maxProcessingDuration, "maxProcessingDuration must not be null");
        if (maxProcessingDuration.isNegative() || maxProcessingDuration.isZero()) {
            throw new IllegalArgumentException("maxProcessingDuration must be > 0");
        }
        if (persistenceBatchSize < 1) {
            throw new IllegalArgumentException("persistenceBatchSize must be >= 1");
        }
    }

    /**
     * Convenience constructor deriving {@code maxRawDiffEntries} from {@code maxChangedFiles}.
     */
    public DiffLimits(
            int maxChangedFiles,
            long maxTotalDiffBytes,
            int maxBlobBytesForDiff,
            int maxPerFilePatchBytes,
            int maxHunksPerFile,
            int maxLinesPerHunk,
            int renameLimit,
            int contextLines,
            Duration maxProcessingDuration,
            int persistenceBatchSize) {
        this(
                maxChangedFiles,
                deriveMaxRawDiffEntries(maxChangedFiles),
                maxTotalDiffBytes,
                maxBlobBytesForDiff,
                maxPerFilePatchBytes,
                maxHunksPerFile,
                maxLinesPerHunk,
                renameLimit,
                contextLines,
                maxProcessingDuration,
                persistenceBatchSize);
    }

    public static DiffLimits defaults() {
        return new DiffLimits(
                DEFAULT_MAX_CHANGED_FILES,
                DEFAULT_MAX_RAW_DIFF_ENTRIES,
                DEFAULT_MAX_TOTAL_DIFF_BYTES,
                DEFAULT_MAX_BLOB_BYTES_FOR_DIFF,
                DEFAULT_MAX_PER_FILE_PATCH_BYTES,
                DEFAULT_MAX_HUNKS_PER_FILE,
                DEFAULT_MAX_LINES_PER_HUNK,
                DEFAULT_RENAME_LIMIT,
                DEFAULT_CONTEXT_LINES,
                DEFAULT_MAX_PROCESSING_DURATION,
                DEFAULT_PERSISTENCE_BATCH_SIZE);
    }

    /**
     * Deterministic SHA-256 fingerprint of the content/output bounds used to distinguish
     * historical {@code PARTIAL} change sets across limit increases.
     */
    public String limitsFingerprint() {
        String raw = "limits-v1:" + maxChangedFiles + ":" + maxRawDiffEntries + ":"
                + maxTotalDiffBytes + ":" + maxBlobBytesForDiff + ":" + maxPerFilePatchBytes + ":"
                + maxHunksPerFile + ":" + maxLinesPerHunk + ":" + renameLimit + ":" + contextLines;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static int deriveMaxRawDiffEntries(int maxChangedFiles) {
        long scaled = Math.max(DEFAULT_MAX_RAW_DIFF_ENTRIES, (long) maxChangedFiles * 4L);
        return (int) Math.min(Integer.MAX_VALUE, scaled);
    }
}
