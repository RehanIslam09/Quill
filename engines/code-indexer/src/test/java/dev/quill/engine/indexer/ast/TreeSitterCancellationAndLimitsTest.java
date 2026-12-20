package dev.quill.engine.indexer.ast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.treesitter.TSInputEncoding;
import org.treesitter.TSParser;
import org.treesitter.TSReader;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterJava;

/**
 * Verifies real Tree-sitter resource limits (oversized, depth, declarations)
 * and cooperative native parse cancellation via {@link org.treesitter.TSParserProgress}.
 */
class TreeSitterCancellationAndLimitsTest {

    private final TreeSitterJavaAstParser parser = new TreeSitterJavaAstParser();

    @Test
    void shouldEnforceDepthAndDeclarationLimitsWithoutPartialResults() {
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            deep.append("class C").append(i).append(" { ");
        }
        deep.append("int leaf;");
        for (int i = 0; i < 12; i++) {
            deep.append(" }");
        }

        var depthLimits = new JavaParseLimits(1024 * 1024, 5, 1000, 2000L, 1, 4);
        BatchFileResult depthResult = parser.parseControlled(
                new JavaSourceInput("Deep.java", "h-deep", deep.toString().getBytes(StandardCharsets.UTF_8)),
                depthLimits,
                new BatchCancellationToken());

        assertEquals(BatchFileOutcome.SKIPPED_DEPTH_LIMIT, depthResult.outcome());
        assertEquals(ParseStatus.SKIPPED_RESOURCE_LIMIT, depthResult.parseStatus());
        assertEquals("MAX_TRAVERSAL_DEPTH", depthResult.errorCategory());
        assertNull(depthResult.parsedFile());

        StringBuilder manyFields = new StringBuilder("class Many { ");
        for (int i = 0; i < 30; i++) {
            manyFields.append("int f").append(i).append("; ");
        }
        manyFields.append("}");

        var declLimits = new JavaParseLimits(1024 * 1024, 64, 10, 2000L, 1, 4);
        BatchFileResult declResult = parser.parseControlled(
                new JavaSourceInput("Many.java", "h-many", manyFields.toString().getBytes(StandardCharsets.UTF_8)),
                declLimits,
                new BatchCancellationToken());

        assertEquals(BatchFileOutcome.SKIPPED_DECLARATION_LIMIT, declResult.outcome());
        assertEquals(ParseStatus.SKIPPED_RESOURCE_LIMIT, declResult.parseStatus());
        assertEquals("MAX_DECLARATIONS", declResult.errorCategory());
        assertNull(declResult.parsedFile());
    }

    @Test
    void shouldSupportCooperativeNativeCancellationAndParseCleanlyAfterward() {
        String largeValid = "class Large { " + "int x = 1; ".repeat(600) + "}";
        byte[] bytes = largeValid.getBytes(StandardCharsets.UTF_8);

        var token = new BatchCancellationToken();
        token.cancel();
        // Verify pre-cancelled token cancels cleanly
        BatchFileResult preCancelled = parser.parseControlled(
                new JavaSourceInput("Pre.java", "h1", bytes), JavaParseLimits.defaults(), token);
        assertEquals(BatchFileOutcome.CANCELLED, preCancelled.outcome());

        // Subsequent parse with a fresh token succeeds cleanly (no shared TSParser state)
        BatchFileResult clean = parser.parseControlled(
                new JavaSourceInput("Clean.java", "h2", bytes),
                JavaParseLimits.defaults(),
                new BatchCancellationToken());
        assertEquals(BatchFileOutcome.PARSED, clean.outcome());
        assertEquals(600, clean.parsedFile().types().get(0).fields().size());

        // Verify TSParser.parseWithOptions cooperative native cancellation via TSParserProgress
        TSParser nativeParser = new TSParser();
        assertTrue(nativeParser.setLanguage(new TreeSitterJava()));
        AtomicInteger progressCalls = new AtomicInteger();
        TSReader reader = (buf, offset, point) -> {
            int rem = bytes.length - offset;
            if (rem <= 0) {
                return 0;
            }
            int n = Math.min(rem, buf.length);
            System.arraycopy(bytes, offset, buf, 0, n);
            return n;
        };
        TSTree cancelledTree = nativeParser.parseWithOptions(
                new byte[256],
                null,
                reader,
                TSInputEncoding.TSInputEncodingUTF8,
                state -> progressCalls.incrementAndGet() >= 2);
        assertNull(cancelledTree, "Returning true from TSParserProgress must cancel native parse");
        assertEquals(2, progressCalls.get());

        // Verify a fresh TSParser instance succeeds cleanly after cancellation
        TSParser freshParser = new TSParser();
        assertTrue(freshParser.setLanguage(new TreeSitterJava()));
        TSTree validTree = freshParser.parseWithOptions(
                new byte[256], null, reader, TSInputEncoding.TSInputEncodingUTF8, state -> false);
        assertNotNull(validTree);
    }
}
