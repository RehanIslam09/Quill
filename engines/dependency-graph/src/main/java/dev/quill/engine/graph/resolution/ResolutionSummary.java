package dev.quill.engine.graph.resolution;

import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable aggregate accounting of deterministic reference resolution outcomes.
 */
public record ResolutionSummary(
        int totalReferences,
        int resolvedCount,
        int unresolvedCount,
        int ambiguousCount,
        int externalCount,
        int unsupportedCount,
        Map<ReferenceKind, Integer> countsByReferenceKind,
        Map<ResolutionMethod, Integer> countsByResolutionMethod) {

    public ResolutionSummary {
        if (totalReferences < 0 || resolvedCount < 0 || unresolvedCount < 0
                || ambiguousCount < 0 || externalCount < 0 || unsupportedCount < 0) {
            throw new IllegalArgumentException("Resolution counts must be >= 0");
        }
        int sum = resolvedCount + unresolvedCount + ambiguousCount + externalCount + unsupportedCount;
        if (totalReferences != sum) {
            throw new IllegalArgumentException(
                    "totalReferences (" + totalReferences + ") must equal sum of status counts (" + sum + ")");
        }
        Objects.requireNonNull(countsByReferenceKind, "countsByReferenceKind must not be null");
        Objects.requireNonNull(countsByResolutionMethod, "countsByResolutionMethod must not be null");
        countsByReferenceKind = countsByReferenceKind.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new EnumMap<>(countsByReferenceKind));
        countsByResolutionMethod = countsByResolutionMethod.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new EnumMap<>(countsByResolutionMethod));
    }

    public static ResolutionSummary fromResolutions(List<ReferenceResolution> resolutions) {
        Objects.requireNonNull(resolutions, "resolutions must not be null");
        int resolved = 0;
        int unresolved = 0;
        int ambiguous = 0;
        int external = 0;
        int unsupported = 0;
        Map<ReferenceKind, Integer> byKind = new EnumMap<>(ReferenceKind.class);
        Map<ResolutionMethod, Integer> byMethod = new EnumMap<>(ResolutionMethod.class);

        for (ReferenceResolution r : resolutions) {
            switch (r.status()) {
                case RESOLVED -> resolved++;
                case UNRESOLVED -> unresolved++;
                case AMBIGUOUS -> ambiguous++;
                case EXTERNAL -> external++;
                case UNSUPPORTED -> unsupported++;
            }
            byKind.merge(r.referenceKind(), 1, Integer::sum);
            byMethod.merge(r.resolutionMethod(), 1, Integer::sum);
        }

        return new ResolutionSummary(
                resolutions.size(),
                resolved,
                unresolved,
                ambiguous,
                external,
                unsupported,
                byKind,
                byMethod);
    }
}
