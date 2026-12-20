package dev.quill.engine.indexer.ast.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.SourceSpan;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class PackageAndImportReferenceTest {

    private final TreeSitterJavaAstParser parser = new TreeSitterJavaAstParser();

    @Test
    void extractsPackageAndAllImportKindsInDeterministicOrderWithExactSpans() {
        String source = """
                package com.example.payment;

                import com.example.PaymentService;
                import com.example.repositories.*;
                import static com.example.Constants.MAX_SIZE;
                import static com.example.Utils.*;

                public class App {}
                """;
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);

        ExtractedFileReferences refs = parser.extractReferences("src/main/java/com/example/payment/App.java",
                "hash-1", bytes);

        assertEquals(ReferenceExtractionStatus.EXTRACTED, refs.status());
        assertEquals("com.example.payment", refs.packageName());
        assertEquals(4, refs.imports().size());

        ImportDirective imp0 = refs.imports().get(0);
        assertEquals("com.example.PaymentService", imp0.importedName());
        assertFalse(imp0.isStatic());
        assertFalse(imp0.isWildcard());
        assertEquals("import com.example.PaymentService;", slice(bytes, imp0.span()));

        ImportDirective imp1 = refs.imports().get(1);
        assertEquals("com.example.repositories.*", imp1.importedName());
        assertFalse(imp1.isStatic());
        assertTrue(imp1.isWildcard());
        assertEquals("import com.example.repositories.*;", slice(bytes, imp1.span()));

        ImportDirective imp2 = refs.imports().get(2);
        assertEquals("com.example.Constants.MAX_SIZE", imp2.importedName());
        assertTrue(imp2.isStatic());
        assertFalse(imp2.isWildcard());
        assertEquals("import static com.example.Constants.MAX_SIZE;", slice(bytes, imp2.span()));

        ImportDirective imp3 = refs.imports().get(3);
        assertEquals("com.example.Utils.*", imp3.importedName());
        assertTrue(imp3.isStatic());
        assertTrue(imp3.isWildcard());
        assertEquals("import static com.example.Utils.*;", slice(bytes, imp3.span()));

        List<ReferenceCandidate> importCandidates = refs.candidates().stream()
                .filter(c -> c.referenceKind() == ReferenceKind.IMPORT)
                .toList();
        assertEquals(4, importCandidates.size());
        for (ReferenceCandidate c : importCandidates) {
            assertNull(c.enclosingSymbolKey());
            assertEquals(AttributionStatus.FILE_LEVEL, c.attributionStatus());
        }
        assertEquals(List.of(
                "com.example.PaymentService",
                "com.example.repositories.*",
                "com.example.Constants.MAX_SIZE",
                "com.example.Utils.*"),
                importCandidates.stream().map(ReferenceCandidate::candidateTargetName).toList());
    }

    @Test
    void handlesDefaultPackageWithoutPackageDeclaration() {
        String source = """
                import java.util.List;

                public class RootClass {}
                """;
        ExtractedFileReferences refs = parser.extractReferences(
                "RootClass.java", null, source.getBytes(StandardCharsets.UTF_8));

        assertEquals(ReferenceExtractionStatus.EXTRACTED, refs.status());
        assertNull(refs.packageName());
        assertEquals(1, refs.imports().size());
        assertEquals("java.util.List", refs.imports().get(0).importedName());
    }

    private static String slice(byte[] bytes, SourceSpan span) {
        return new String(bytes, span.startByte(), span.endByte() - span.startByte(), StandardCharsets.UTF_8);
    }
}
