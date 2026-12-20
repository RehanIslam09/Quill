package dev.quill.engine.graph.resolution;

import dev.quill.engine.indexer.ast.SourceSpan;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import java.util.List;
import java.util.Objects;

/**
 * Immutable deterministic resolution outcome for one {@code ReferenceCandidate}.
 */
public record ReferenceResolution(
        String sourceFilePath,
        String sourceSymbolKey,
        ReferenceKind referenceKind,
        String candidateTargetName,
        String qualifierName,
        Integer arity,
        String resolvedTargetSymbolKey,
        String externalFqn,
        ResolutionStatus status,
        ResolutionMethod resolutionMethod,
        List<String> candidateTargetSymbolKeys,
        SourceSpan sourceSpan,
        String diagnosticCode) {

    public ReferenceResolution {
        if (sourceFilePath == null || sourceFilePath.isBlank()) {
            throw new IllegalArgumentException("sourceFilePath must not be blank");
        }
        Objects.requireNonNull(referenceKind, "referenceKind must not be null");
        if (candidateTargetName == null || candidateTargetName.isBlank()) {
            throw new IllegalArgumentException("candidateTargetName must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(resolutionMethod, "resolutionMethod must not be null");
        candidateTargetSymbolKeys = List.copyOf(
                Objects.requireNonNull(candidateTargetSymbolKeys, "candidateTargetSymbolKeys must not be null"));
        if (status == ResolutionStatus.RESOLVED
                && (resolvedTargetSymbolKey == null || resolvedTargetSymbolKey.isBlank())) {
            throw new IllegalArgumentException("resolvedTargetSymbolKey must be present when RESOLVED");
        }
        if (status != ResolutionStatus.RESOLVED && resolvedTargetSymbolKey != null) {
            throw new IllegalArgumentException("resolvedTargetSymbolKey must be null when not RESOLVED");
        }
        if (status == ResolutionStatus.AMBIGUOUS && candidateTargetSymbolKeys.size() < 2) {
            throw new IllegalArgumentException("AMBIGUOUS resolution must preserve at least 2 candidate keys");
        }
        Objects.requireNonNull(sourceSpan, "sourceSpan must not be null");
    }
}
