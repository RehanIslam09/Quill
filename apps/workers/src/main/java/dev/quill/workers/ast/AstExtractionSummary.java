package dev.quill.workers.ast;

import dev.quill.engine.indexer.ast.BatchFileOutcome;
import java.util.List;
import java.util.Objects;

/**
 * Immutable summary of a repository-level Java AST extraction run.
 */
public record AstExtractionSummary(
        int totalDiscoveredFiles,
        int eligibleJavaFiles,
        int totalSubmitted,
        int parsedCleanCount,
        int parsedWithErrorsCount,
        int resourceLimitedCount,
        int failedCount,
        int cancelledCount,
        int batchesProcessed,
        int consumerFailures,
        boolean cancelled,
        long totalDurationMillis,
        List<AstFileDiagnostic> diagnostics) {

    public record AstFileDiagnostic(
            String filePath,
            BatchFileOutcome outcome,
            String errorCategory,
            String diagnosticMessage) {
    }

    public AstExtractionSummary {
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics must not be null"));
    }
}
