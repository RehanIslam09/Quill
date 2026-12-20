package dev.quill.engine.indexer.ast;

import java.util.List;
import java.util.Objects;

/**
 * Immutable aggregate result of a bounded batch Java AST extraction run,
 * preserving deterministic input order in {@link #results()}.
 */
public record BatchJavaParseResult(
        int totalSubmitted,
        int parsedCleanCount,
        int parsedWithErrorsCount,
        int failedCount,
        int timedOutCount,
        int cancelledCount,
        int skippedResourceLimitCount,
        long totalDurationMillis,
        List<BatchFileResult> results) {

    public BatchJavaParseResult {
        if (totalSubmitted < 0 || totalDurationMillis < 0) {
            throw new IllegalArgumentException("counts and duration must be >= 0");
        }
        results = List.copyOf(Objects.requireNonNull(results, "results must not be null"));
    }
}
