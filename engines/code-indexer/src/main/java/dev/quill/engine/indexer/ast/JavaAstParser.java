package dev.quill.engine.indexer.ast;

import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;
import dev.quill.engine.indexer.ast.reference.ParsedJavaFileWithReferences;
import dev.quill.engine.indexer.ast.reference.ReferenceExtractionStatus;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/**
 * Parser-agnostic abstraction for syntactic Java AST extraction.
 */
public interface JavaAstParser {

    /**
     * Minimal parse result retained from Phase 2C.1 native parser smoke verification.
     */
    record JavaSmokeParseResult(
            String rootNodeType,
            boolean hasSyntaxError,
            List<String> topLevelTypeNames) {
    }

    /**
     * Parses raw UTF-8 Java source bytes into an immutable {@link ParsedJavaFile}.
     *
     * @param filePath    normalized repository-relative path
     * @param contentHash SHA-256 content hash (nullable if not yet computed)
     * @param rawBytes    exact original file bytes
     * @return deterministic syntactic extraction result
     */
    ParsedJavaFile parse(String filePath, String contentHash, byte[] rawBytes);

    /**
     * Extracts syntactic reference candidates from raw UTF-8 Java source bytes.
     *
     * @param filePath    normalized repository-relative path
     * @param contentHash SHA-256 content hash (nullable if not yet computed)
     * @param rawBytes    exact original file bytes
     * @return deterministic syntactic reference extraction result
     */
    default ExtractedFileReferences extractReferences(String filePath, String contentHash, byte[] rawBytes) {
        return parseWithReferences(filePath, contentHash, rawBytes).references();
    }

    /**
     * Parses declarations and extracts syntactic reference candidates in a single pass.
     *
     * @param filePath    normalized repository-relative path
     * @param contentHash SHA-256 content hash (nullable if not yet computed)
     * @param rawBytes    exact original file bytes
     * @return combined AST and reference extraction result
     */
    default ParsedJavaFileWithReferences parseWithReferences(String filePath, String contentHash, byte[] rawBytes) {
        ParsedJavaFile parsed = parse(filePath, contentHash, rawBytes);
        ReferenceExtractionStatus refStatus = switch (parsed.status()) {
            case PARSED -> ReferenceExtractionStatus.EXTRACTED;
            case PARSED_WITH_ERRORS -> ReferenceExtractionStatus.EXTRACTED_WITH_ERRORS;
            case SKIPPED_RESOURCE_LIMIT -> ReferenceExtractionStatus.SKIPPED_RESOURCE_LIMIT;
            case FAILED -> ReferenceExtractionStatus.FAILED;
        };
        ExtractedFileReferences emptyRefs = new ExtractedFileReferences(
                parsed.filePath(),
                parsed.contentHash(),
                refStatus,
                parsed.packageName(),
                java.util.List.of(),
                java.util.List.of(),
                parsed.syntaxErrorCount(),
                parsed.diagnosticSummary(),
                parsed.provenance());
        return new ParsedJavaFileWithReferences(parsed, emptyRefs);
    }

    /**
     * Parses a Java source input under explicit resource limits and cooperative cancellation.
     *
     * @param input             source input
     * @param limits            resource limits
     * @param cancellationToken cooperative cancellation token
     * @return controlled per-file batch outcome
     */
    default BatchFileResult parseControlled(
            JavaSourceInput input,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken) {
        Objects.requireNonNull(input, "input must not be null");
        Objects.requireNonNull(limits, "limits must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        long startNanos = System.nanoTime();
        if (cancellationToken.isCancelled()) {
            return new BatchFileResult(
                    input.filePath(), BatchFileOutcome.CANCELLED, null, null, 0L,
                    "CANCELLED", "Cancelled before parse");
        }
        if (input.byteLength() > limits.maxFileSizeBytes()) {
            return new BatchFileResult(
                    input.filePath(), BatchFileOutcome.SKIPPED_OVERSIZED, null,
                    ParseStatus.SKIPPED_RESOURCE_LIMIT, 0L,
                    "OVERSIZED_FILE", "File exceeds maxFileSizeBytes=" + limits.maxFileSizeBytes());
        }
        ParsedJavaFile parsed = parse(input.filePath(), input.contentHash(), input.rawBytes());
        long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
        BatchFileOutcome outcome = switch (parsed.status()) {
            case PARSED -> BatchFileOutcome.PARSED;
            case PARSED_WITH_ERRORS -> BatchFileOutcome.PARSED_WITH_ERRORS;
            case SKIPPED_RESOURCE_LIMIT -> BatchFileOutcome.TIMED_OUT;
            case FAILED -> BatchFileOutcome.FAILED;
        };
        return new BatchFileResult(
                input.filePath(), outcome, parsed, parsed.status(), durationMs,
                parsed.status() == ParseStatus.FAILED ? "PARSE_FAILED" : null,
                parsed.diagnosticSummary());
    }

    default BatchFileResult parseControlledWithReferences(
            JavaSourceInput input,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken) {
        return parseControlled(input, limits, cancellationToken);
    }

    default JavaSmokeParseResult parseSmoke(String source) {
        Objects.requireNonNull(source, "source must not be null");
        ParsedJavaFile parsed = parse("Smoke.java", null, source.getBytes(StandardCharsets.UTF_8));
        List<String> topLevelNames = parsed.types().stream()
                .map(ExtractedType::simpleName)
                .toList();
        return new JavaSmokeParseResult(
                "program",
                parsed.status() != ParseStatus.PARSED,
                topLevelNames);
    }
}
