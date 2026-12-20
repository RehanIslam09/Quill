package dev.quill.engine.graph.resolution;

import java.util.List;
import java.util.Objects;

/**
 * Immutable resolution result for a single Java source file within a specific repository version.
 */
public record FileResolutionResult(
        String repositoryVersionId,
        String filePath,
        List<ReferenceResolution> resolutions,
        ResolutionSummary summary) {

    public FileResolutionResult {
        if (repositoryVersionId == null || repositoryVersionId.isBlank()) {
            throw new IllegalArgumentException("repositoryVersionId must not be blank");
        }
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        resolutions = List.copyOf(Objects.requireNonNull(resolutions, "resolutions must not be null"));
        Objects.requireNonNull(summary, "summary must not be null");
    }
}
