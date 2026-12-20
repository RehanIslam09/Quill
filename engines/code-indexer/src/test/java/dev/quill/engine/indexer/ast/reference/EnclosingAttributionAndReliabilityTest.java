package dev.quill.engine.indexer.ast.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.ast.JavaParseLimits;
import dev.quill.engine.indexer.ast.JavaSourceInput;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.ast.SourceSpan;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class EnclosingAttributionAndReliabilityTest {

    private final TreeSitterJavaAstParser parser = new TreeSitterJavaAstParser();

    @Test
    void attributesFieldStaticAndInstanceInitializersProperly() {
        String source = """
                package com.example;

                public class InitTest {
                    private final Helper helper = HelperFactory.create();

                    static {
                        Registry.registerStatic();
                    }

                    {
                        Registry.registerInstance();
                    }
                }
                """;

        ExtractedFileReferences refs = parser.extractReferences(
                "InitTest.java", null, source.getBytes(StandardCharsets.UTF_8));

        assertTrue(refs.candidates().stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CALL
                && "create".equals(c.candidateTargetName())
                && "java:v1:FIELD:com.example.InitTest#helper".equals(c.enclosingSymbolKey())
                && c.attributionStatus() == AttributionStatus.ATTRIBUTED));

        List<ReferenceCandidate> initCalls = refs.candidates().stream()
                .filter(c -> c.referenceKind() == ReferenceKind.CALL
                        && ("registerStatic".equals(c.candidateTargetName())
                        || "registerInstance".equals(c.candidateTargetName())))
                .toList();
        assertEquals(2, initCalls.size());
        for (ReferenceCandidate c : initCalls) {
            assertNull(c.enclosingSymbolKey());
            assertEquals(AttributionStatus.UNATTRIBUTED_INITIALIZER, c.attributionStatus());
        }
    }

    @Test
    void preservesExactByteSpansWithBomCrlfAndNonAscii() {
        String body = "package com.example;\r\n// café résumé\r\npublic class Demo {\r\n"
                + "    private CaféService service;\r\n"
                + "    public void run() { service.ping(); }\r\n"
                + "}\r\n";
        byte[] utf8 = body.getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[3 + utf8.length];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(utf8, 0, withBom, 3, utf8.length);

        ParsedJavaFileWithReferences combined = parser.parseWithReferences("Demo.java", "h1", withBom);
        assertEquals(ParseStatus.PARSED, combined.parsedFile().status());
        assertEquals(ReferenceExtractionStatus.EXTRACTED, combined.references().status());

        ReferenceCandidate fieldType = combined.references().candidates().stream()
                .filter(c -> c.referenceKind() == ReferenceKind.TYPE_REF
                        && "CaféService".equals(c.candidateTargetName()))
                .findFirst()
                .orElseThrow();
        SourceSpan span = fieldType.sourceSpan();
        String sliced = new String(withBom, span.startByte(), span.endByte() - span.startByte(),
                StandardCharsets.UTF_8);
        assertEquals("CaféService", sliced);
        assertEquals(4, span.startLine());

        ReferenceCandidate call = combined.references().candidates().stream()
                .filter(c -> c.referenceKind() == ReferenceKind.CALL && "ping".equals(c.candidateTargetName()))
                .findFirst()
                .orElseThrow();
        String callSliced = new String(withBom, call.sourceSpan().startByte(),
                call.sourceSpan().endByte() - call.sourceSpan().startByte(), StandardCharsets.UTF_8);
        assertEquals("service.ping()", callSliced);
    }

    @Test
    void handlesSyntaxErrorsEmptyInvalidUtf8CancellationAndLimitsDeterministically() {
        // Recoverable syntax error
        String broken = """
                package com.example;
                public class Broken {
                    public void ok() { helper.run(); }
                    public void bad( {
                }
                """;
        ExtractedFileReferences brokenRefs = parser.extractReferences(
                "Broken.java", null, broken.getBytes(StandardCharsets.UTF_8));
        assertEquals(ReferenceExtractionStatus.EXTRACTED_WITH_ERRORS, brokenRefs.status());
        assertTrue(brokenRefs.syntaxErrorCount() > 0);
        assertTrue(brokenRefs.candidates().stream().anyMatch(
                c -> c.referenceKind() == ReferenceKind.CALL && "run".equals(c.candidateTargetName())));

        // Deterministic repeat extraction
        ExtractedFileReferences brokenRefs2 = parser.extractReferences(
                "Broken.java", null, broken.getBytes(StandardCharsets.UTF_8));
        assertEquals(brokenRefs, brokenRefs2);

        // Empty source
        ExtractedFileReferences emptyRefs = parser.extractReferences("Empty.java", null, new byte[0]);
        assertEquals(ReferenceExtractionStatus.EXTRACTED, emptyRefs.status());
        assertTrue(emptyRefs.candidates().isEmpty());

        // Invalid UTF-8
        ExtractedFileReferences badUtf8 = parser.extractReferences(
                "Bad.java", null, new byte[]{(byte) 0xFF, (byte) 0xFE, 0x00});
        assertEquals(ReferenceExtractionStatus.FAILED, badUtf8.status());

        // Cancelled token
        var token = new BatchCancellationToken();
        token.cancel();
        ExtractedFileReferences cancelled = parser.extractReferencesControlled(
                new JavaSourceInput("A.java", null, "class A {}".getBytes(StandardCharsets.UTF_8)),
                JavaParseLimits.defaults(),
                token);
        assertEquals(ReferenceExtractionStatus.SKIPPED_RESOURCE_LIMIT, cancelled.status());

        // Depth limit
        var shallowLimits = new JavaParseLimits(1024 * 1024, 2, 2000, 2000L, 1, 16);
        String nested = "package a; class A { class B { class C {} } }";
        ExtractedFileReferences depthLimited = parser.extractReferencesControlled(
                new JavaSourceInput("A.java", null, nested.getBytes(StandardCharsets.UTF_8)),
                shallowLimits,
                new BatchCancellationToken());
        assertEquals(ReferenceExtractionStatus.SKIPPED_RESOURCE_LIMIT, depthLimited.status());
    }
}
