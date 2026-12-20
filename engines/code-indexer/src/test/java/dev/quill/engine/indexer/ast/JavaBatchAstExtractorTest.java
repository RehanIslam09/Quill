package dev.quill.engine.indexer.ast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Verifies bounded batch extraction, deterministic ordering, concurrency bounds,
 * failure isolation, cancellation, and thread cleanup.
 */
class JavaBatchAstExtractorTest {

    @Test
    void shouldHandleEmptyAndSingleFileBatches() {
        var extractor = new JavaBatchAstExtractor(new TreeSitterJavaAstParser());
        var limits = JavaParseLimits.defaults();

        BatchJavaParseResult empty = extractor.extractBatch(List.of(), limits);
        assertEquals(0, empty.totalSubmitted());
        assertTrue(empty.results().isEmpty());

        var singleInput = new JavaSourceInput(
                "One.java", "h1", "public class One {}".getBytes(StandardCharsets.UTF_8));
        BatchJavaParseResult single = extractor.extractBatch(List.of(singleInput), limits);
        assertEquals(1, single.totalSubmitted());
        assertEquals(1, single.parsedCleanCount());
        assertEquals(BatchFileOutcome.PARSED, single.results().get(0).outcome());
    }

    @Test
    void shouldPreserveInputOrderAndIsolateFailuresAcrossMixedBatch() {
        var extractor = new JavaBatchAstExtractor(new TreeSitterJavaAstParser());
        var limits = new JavaParseLimits(128, 8, 20, 2000L, 2, 4);

        List<JavaSourceInput> inputs = List.of(
                new JavaSourceInput("A_Valid.java", "h1", "public class A {}".getBytes(StandardCharsets.UTF_8)),
                new JavaSourceInput("B_Err.java", "h2", "public class B { int x = ; }".getBytes(StandardCharsets.UTF_8)),
                new JavaSourceInput("C_Empty.java", "h3", new byte[0]),
                new JavaSourceInput("D_BadUtf8.java", "h4", new byte[] {'c', (byte) 0xFF, (byte) 0xFE}),
                new JavaSourceInput("E_Oversized.java", "h5", ("class Big { " + "int x;".repeat(40) + "}")
                        .getBytes(StandardCharsets.UTF_8)),
                new JavaSourceInput("F_Valid.java", "h6", "public interface F {}".getBytes(StandardCharsets.UTF_8))
        );

        BatchJavaParseResult first = extractor.extractBatch(inputs, limits);
        BatchJavaParseResult second = extractor.extractBatch(inputs, limits);

        assertEquals(6, first.totalSubmitted());
        assertEquals(3, first.parsedCleanCount());
        assertEquals(1, first.parsedWithErrorsCount());
        assertEquals(1, first.failedCount());
        assertEquals(1, first.skippedResourceLimitCount());

        assertEquals(List.of(
                "A_Valid.java", "B_Err.java", "C_Empty.java", "D_BadUtf8.java", "E_Oversized.java", "F_Valid.java"),
                first.results().stream().map(BatchFileResult::filePath).toList());
        assertEquals(BatchFileOutcome.PARSED, first.results().get(0).outcome());
        assertEquals(BatchFileOutcome.PARSED_WITH_ERRORS, first.results().get(1).outcome());
        assertEquals(BatchFileOutcome.PARSED, first.results().get(2).outcome());
        assertEquals(BatchFileOutcome.FAILED, first.results().get(3).outcome());
        assertEquals(BatchFileOutcome.SKIPPED_OVERSIZED, first.results().get(4).outcome());
        assertEquals(BatchFileOutcome.PARSED, first.results().get(5).outcome());

        // Repeated run determinism (ignoring timing)
        for (int i = 0; i < inputs.size(); i++) {
            assertEquals(first.results().get(i).outcome(), second.results().get(i).outcome());
            assertEquals(first.results().get(i).parsedFile(), second.results().get(i).parsedFile());
        }
    }

    @Test
    void shouldEnforceBoundedConcurrencyPreserveOrderOnOutOfOrderCompletionAndShutdownThreads() throws Exception {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        CountDownLatch secondFinished = new CountDownLatch(1);

        JavaAstParser coordinatedParser = new JavaAstParser() {
            @Override
            public ParsedJavaFile parse(String filePath, String contentHash, byte[] rawBytes) {
                throw new UnsupportedOperationException();
            }

            @Override
            public BatchFileResult parseControlled(
                    JavaSourceInput input, JavaParseLimits limits, BatchCancellationToken token) {
                int now = active.incrementAndGet();
                peak.accumulateAndGet(now, Math::max);
                try {
                    if ("0.java".equals(input.filePath())) {
                        secondFinished.await(5, TimeUnit.SECONDS);
                    }
                    if ("2_throw.java".equals(input.filePath())) {
                        throw new IllegalStateException("boom");
                    }
                    if ("1.java".equals(input.filePath())) {
                        secondFinished.countDown();
                    }
                    var parsed = new ParsedJavaFile(
                            input.filePath(), input.contentHash(), ParseStatus.PARSED,
                            null, List.of(), List.of(), 0, null, TreeSitterJavaAstParser.PROVENANCE);
                    return new BatchFileResult(
                            input.filePath(), BatchFileOutcome.PARSED, parsed, ParseStatus.PARSED, 0L, null, null);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return new BatchFileResult(
                            input.filePath(), BatchFileOutcome.CANCELLED, null, null, 0L, "INTERRUPTED", null);
                } finally {
                    active.decrementAndGet();
                }
            }
        };

        var extractor = new JavaBatchAstExtractor(coordinatedParser);
        var limits = new JavaParseLimits(1024, 10, 50, 2000L, 2, 2);
        List<JavaSourceInput> inputs = List.of(
                new JavaSourceInput("0.java", "h0", new byte[] {'a'}),
                new JavaSourceInput("1.java", "h1", new byte[] {'b'}),
                new JavaSourceInput("2_throw.java", "h2", new byte[] {'c'}),
                new JavaSourceInput("3.java", "h3", new byte[] {'d'})
        );

        BatchJavaParseResult result = extractor.extractBatch(inputs, limits);
        assertEquals(4, result.totalSubmitted());
        assertEquals(3, result.parsedCleanCount());
        assertEquals(1, result.failedCount());
        assertTrue(peak.get() <= 2, "Peak concurrency exceeded limit: " + peak.get());
        assertEquals(List.of("0.java", "1.java", "2_throw.java", "3.java"),
                result.results().stream().map(BatchFileResult::filePath).toList());
        assertEquals(BatchFileOutcome.FAILED, result.results().get(2).outcome());
        assertEquals("PARSER_EXCEPTION", result.results().get(2).errorCategory());
        assertNull(result.results().get(2).parsedFile());

        boolean leaked = Thread.getAllStackTraces().keySet().stream()
                .anyMatch(t -> t.getName().startsWith("quill-ast-parser-") && t.isAlive());
        assertFalse(leaked, "Expected all quill-ast-parser threads to terminate before extractBatch returned");
    }

    @Test
    void shouldRespectPreCancelledToken() {
        var extractor = new JavaBatchAstExtractor(new TreeSitterJavaAstParser());
        var token = new BatchCancellationToken();
        token.cancel();

        BatchJavaParseResult result = extractor.extractBatch(
                List.of(new JavaSourceInput("A.java", "h", "class A {}".getBytes(StandardCharsets.UTF_8))),
                JavaParseLimits.defaults(),
                token);

        assertEquals(1, result.totalSubmitted());
        assertEquals(1, result.cancelledCount());
        assertEquals(BatchFileOutcome.CANCELLED, result.results().get(0).outcome());
    }
}
