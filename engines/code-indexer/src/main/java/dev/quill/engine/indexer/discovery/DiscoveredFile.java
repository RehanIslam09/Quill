package dev.quill.engine.indexer.discovery;

import java.util.Objects;

/**
 * Immutable metadata record for a single discovered repository file.
 */
public record DiscoveredFile(
        String relativePath,
        String fileName,
        String extension,
        FileLanguage language,
        FileCategory category,
        long sizeBytes,
        String contentHash,
        int lineCount,
        boolean binary,
        boolean generated,
        boolean vendored,
        boolean excluded,
        ExclusionReason exclusionReason,
        IndexabilityStatus indexabilityStatus) {

    public DiscoveredFile {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("relativePath must not be blank");
        }
        Objects.requireNonNull(fileName, "fileName must not be null");
        Objects.requireNonNull(extension, "extension must not be null");
        Objects.requireNonNull(language, "language must not be null");
        Objects.requireNonNull(category, "category must not be null");
        Objects.requireNonNull(exclusionReason, "exclusionReason must not be null");
        Objects.requireNonNull(indexabilityStatus, "indexabilityStatus must not be null");
    }
}
