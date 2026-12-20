package dev.quill.engine.indexer.symbol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.JavaAstParser;
import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.ast.ParsedJavaFile;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import dev.quill.engine.indexer.symbol.AstToSemanticSymbolMapper.MappingResult;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Verifies deterministic versioned symbol identity generation and AST-to-symbol mapping.
 */
class JavaSymbolIdentityAndMappingTest {

    private final JavaAstParser parser = new TreeSitterJavaAstParser();
    private final AstToSemanticSymbolMapper mapper = new AstToSemanticSymbolMapper();

    @Test
    void shouldDistinguishOverloadsConstructorsFieldsNestedTypesAndAnnotations() {
        String code = """
                package com.example;

                public class PaymentService {
                    private String status;
                    public PaymentService() {}
                    public void PaymentService(int x) {}
                    public void process(String value) {}
                    public void process(Long value) {}
                    public void status() {}
                    public interface Callback {}
                    public @interface Audited {}
                    public enum Mode { FAST }
                    public record Receipt(String id) {}
                }
                """;

        ParsedJavaFile parsed = parser.parse(
                "src/main/java/com/example/PaymentService.java", "h1", code.getBytes(StandardCharsets.UTF_8));
        MappingResult res = mapper.map(parsed);
        assertEquals(0, res.duplicateIdentityConflicts());

        List<SemanticSymbol> syms = res.symbols();
        Set<String> keys = new HashSet<>();
        syms.forEach(s -> assertTrue(keys.add(s.symbolKey()), "Duplicate key: " + s.symbolKey()));

        SemanticSymbol cls = bySimpleName(syms, JavaDeclarationKind.CLASS, "PaymentService");
        assertEquals("java:v1:CLASS:com.example.PaymentService", cls.symbolKey());
        assertNull(cls.parentSymbolKey());

        SemanticSymbol ctor = bySimpleName(syms, JavaDeclarationKind.CONSTRUCTOR, "PaymentService");
        SemanticSymbol methodSameName = syms.stream()
                .filter(s -> s.kind() == JavaDeclarationKind.METHOD && "PaymentService".equals(s.simpleName()))
                .findFirst().orElseThrow();
        assertNotEquals(ctor.symbolKey(), methodSameName.symbolKey());

        SemanticSymbol fieldStatus = bySimpleName(syms, JavaDeclarationKind.FIELD, "status");
        SemanticSymbol methodStatus = bySimpleName(syms, JavaDeclarationKind.METHOD, "status");
        assertNotEquals(fieldStatus.symbolKey(), methodStatus.symbolKey());

        List<SemanticSymbol> overloads = syms.stream()
                .filter(s -> s.kind() == JavaDeclarationKind.METHOD && "process".equals(s.simpleName()))
                .toList();
        assertEquals(2, overloads.size());
        assertEquals("java:v1:METHOD:com.example.PaymentService#process(String)", overloads.get(0).symbolKey());
        assertEquals("java:v1:METHOD:com.example.PaymentService#process(Long)", overloads.get(1).symbolKey());

        SemanticSymbol iface = bySimpleName(syms, JavaDeclarationKind.INTERFACE, "Callback");
        SemanticSymbol ann = bySimpleName(syms, JavaDeclarationKind.ANNOTATION, "Audited");
        assertEquals(cls.symbolKey(), iface.parentSymbolKey());
        assertEquals(cls.symbolKey(), ann.parentSymbolKey());
        assertNotEquals(iface.kind(), ann.kind());
    }

    @Test
    void shouldKeepIdentityStableAcrossFormattingAndLineChangesAndDeduplicateConflicts() {
        String v1 = "package com.ex;\npublic class A {\n    public void m(final String x) {}\n}\n";
        String v2 = "package com.ex;\n\n\n// moved down\npublic class A {\n    public   void   m(\n"
                + "        String renamedParam\n    ) {}\n}\n";

        MappingResult m1 = mapper.map(parser.parse("A.java", "h1", v1.getBytes(StandardCharsets.UTF_8)));
        MappingResult m2 = mapper.map(parser.parse("A.java", "h2", v2.getBytes(StandardCharsets.UTF_8)));

        SemanticSymbol method1 = bySimpleName(m1.symbols(), JavaDeclarationKind.METHOD, "m");
        SemanticSymbol method2 = bySimpleName(m2.symbols(), JavaDeclarationKind.METHOD, "m");
        assertEquals(method1.symbolKey(), method2.symbolKey());
        assertNotEquals(method1.startLine(), method2.startLine());

        // Duplicate method in same file -> deduplicated cleanly
        String dup = "class Dup { void x() {} void x() {} }";
        MappingResult dupRes = mapper.map(parser.parse("Dup.java", "h3", dup.getBytes(StandardCharsets.UTF_8)));
        assertEquals(1, dupRes.duplicateIdentityConflicts());
        assertEquals(2, dupRes.symbols().size());

        // Failed file skipped
        ParsedJavaFile failed = parser.parse("Bad.java", "h4", new byte[] {(byte) 0xFF, (byte) 0xFE});
        assertEquals(ParseStatus.FAILED, failed.status());
        assertTrue(mapper.map(failed).skippedDueToParseStatus());
    }

    private static SemanticSymbol bySimpleName(List<SemanticSymbol> list, JavaDeclarationKind kind, String name) {
        return list.stream()
                .filter(s -> s.kind() == kind && name.equals(s.simpleName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing " + kind + " " + name));
    }
}
