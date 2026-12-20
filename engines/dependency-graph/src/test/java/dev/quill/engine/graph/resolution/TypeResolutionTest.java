package dev.quill.engine.graph.resolution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.ParsedJavaFile;
import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;
import dev.quill.engine.indexer.ast.reference.ParsedJavaFileWithReferences;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import dev.quill.engine.indexer.symbol.AstToSemanticSymbolMapper;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TypeResolutionTest {

    private final TreeSitterJavaAstParser parser = new TreeSitterJavaAstParser();
    private final AstToSemanticSymbolMapper mapper = new AstToSemanticSymbolMapper();
    private final DeterministicReferenceResolver resolver = new DeterministicReferenceResolver();

    @Test
    void resolvesTypePrecedenceAndHandlesExternalAndAmbiguousWildcards() {
        List<SemanticSymbol> allSymbols = new ArrayList<>();
        allSymbols.addAll(mapSymbols("RepoA.java", """
                package com.example.a;
                public class Payment {}
                """));
        allSymbols.addAll(mapSymbols("RepoB.java", """
                package com.example.b;
                public class Payment {}
                """));
        allSymbols.addAll(mapSymbols("SamePkgHelper.java", """
                package com.example.app;
                public class SamePkgHelper {}
                """));
        allSymbols.addAll(mapSymbols("ExplicitTarget.java", """
                package com.example.ext;
                public class ExplicitTarget {}
                """));
        allSymbols.addAll(mapSymbols("WildcardUnique.java", """
                package com.example.a;
                public class WildcardUnique {}
                """));

        String appSource = """
                package com.example.app;

                import com.example.ext.ExplicitTarget;
                import com.example.a.*;
                import com.example.b.*;
                import java.util.List;

                public class App {
                    public static class Nested {}

                    private com.example.b.Payment fqnField;
                    private Nested nestedField;
                    private ExplicitTarget explicitField;
                    private SamePkgHelper samePkgField;
                    private WildcardUnique wildcardField;
                    private Payment ambiguousField;
                    private String javaLangField;
                    private List<MissingType> externalAndMissing;
                }
                """;

        ParsedJavaFileWithReferences appParsed = parser.parseWithReferences(
                "App.java", null, appSource.getBytes(StandardCharsets.UTF_8));
        allSymbols.addAll(mapper.map(appParsed.parsedFile()).symbols());

        VersionSymbolIndex index = VersionSymbolIndex.build("ver-1", allSymbols);
        FileResolutionResult result = resolver.resolve(index, appParsed.references());

        assertResolution(result, ReferenceKind.TYPE_REF, "com.example.b.Payment",
                ResolutionStatus.RESOLVED, ResolutionMethod.FULLY_QUALIFIED_NAME,
                "java:v1:CLASS:com.example.b.Payment");
        assertResolution(result, ReferenceKind.TYPE_REF, "Nested",
                ResolutionStatus.RESOLVED, ResolutionMethod.ENCLOSING_TYPE,
                "java:v1:CLASS:com.example.app.App.Nested");
        assertResolution(result, ReferenceKind.TYPE_REF, "ExplicitTarget",
                ResolutionStatus.RESOLVED, ResolutionMethod.EXPLICIT_IMPORT,
                "java:v1:CLASS:com.example.ext.ExplicitTarget");
        assertResolution(result, ReferenceKind.TYPE_REF, "SamePkgHelper",
                ResolutionStatus.RESOLVED, ResolutionMethod.SAME_PACKAGE,
                "java:v1:CLASS:com.example.app.SamePkgHelper");
        assertResolution(result, ReferenceKind.TYPE_REF, "WildcardUnique",
                ResolutionStatus.RESOLVED, ResolutionMethod.WILDCARD_IMPORT,
                "java:v1:CLASS:com.example.a.WildcardUnique");

        ReferenceResolution ambiguous = find(result, ReferenceKind.TYPE_REF, "Payment");
        assertEquals(ResolutionStatus.AMBIGUOUS, ambiguous.status());
        assertNull(ambiguous.resolvedTargetSymbolKey());
        assertEquals(List.of(
                "java:v1:CLASS:com.example.a.Payment",
                "java:v1:CLASS:com.example.b.Payment"),
                ambiguous.candidateTargetSymbolKeys());

        ReferenceResolution javaLang = find(result, ReferenceKind.TYPE_REF, "String");
        assertEquals(ResolutionStatus.EXTERNAL, javaLang.status());
        assertEquals(ResolutionMethod.JAVA_LANG, javaLang.resolutionMethod());
        assertEquals("java.lang.String", javaLang.externalFqn());

        ReferenceResolution externalList = find(result, ReferenceKind.TYPE_REF, "List");
        assertEquals(ResolutionStatus.EXTERNAL, externalList.status());
        assertEquals("java.util.List", externalList.externalFqn());

        ReferenceResolution missing = find(result, ReferenceKind.TYPE_REF, "MissingType");
        assertEquals(ResolutionStatus.UNRESOLVED, missing.status());
        assertNull(missing.resolvedTargetSymbolKey());

        ResolutionSummary s = result.summary();
        assertEquals(s.totalReferences(),
                s.resolvedCount() + s.unresolvedCount() + s.ambiguousCount()
                        + s.externalCount() + s.unsupportedCount());
    }

    private List<SemanticSymbol> mapSymbols(String path, String source) {
        ParsedJavaFile parsed = parser.parse(path, null, source.getBytes(StandardCharsets.UTF_8));
        return mapper.map(parsed).symbols();
    }

    private static ReferenceResolution find(FileResolutionResult result, ReferenceKind kind, String target) {
        return result.resolutions().stream()
                .filter(r -> r.referenceKind() == kind && target.equals(r.candidateTargetName()))
                .findFirst()
                .orElseThrow();
    }

    private static void assertResolution(
            FileResolutionResult result,
            ReferenceKind kind,
            String target,
            ResolutionStatus expectedStatus,
            ResolutionMethod expectedMethod,
            String expectedKey) {
        ReferenceResolution res = find(result, kind, target);
        assertEquals(expectedStatus, res.status());
        assertEquals(expectedMethod, res.resolutionMethod());
        assertEquals(expectedKey, res.resolvedTargetSymbolKey());
        assertTrue(res.candidateTargetSymbolKeys().isEmpty());
    }
}
