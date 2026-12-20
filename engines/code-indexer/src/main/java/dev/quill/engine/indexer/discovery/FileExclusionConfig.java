package dev.quill.engine.indexer.discovery;

import java.util.Set;

/**
 * Configuration for repository file exclusion and size limits.
 */
public record FileExclusionConfig(
        long maxFileSizeBytes,
        boolean respectGitIgnore,
        Set<String> userExcludedPrefixes,
        Set<String> overrideIncludePrefixes) {

    public static final long DEFAULT_MAX_FILE_SIZE_BYTES = 1_048_576L;

    public FileExclusionConfig {
        if (maxFileSizeBytes < 1L) {
            throw new IllegalArgumentException("maxFileSizeBytes must be >= 1");
        }
        userExcludedPrefixes = userExcludedPrefixes == null ? Set.of() : Set.copyOf(userExcludedPrefixes);
        overrideIncludePrefixes = overrideIncludePrefixes == null ? Set.of() : Set.copyOf(overrideIncludePrefixes);
    }

    public static FileExclusionConfig defaults() {
        return new FileExclusionConfig(DEFAULT_MAX_FILE_SIZE_BYTES, true, Set.of(), Set.of());
    }
}
