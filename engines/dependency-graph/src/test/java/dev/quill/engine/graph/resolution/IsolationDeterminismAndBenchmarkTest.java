package dev.quill.engine.graph.resolution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.ParseProvenance;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.ast.SourceSpan;
import dev.quill.engine.indexer.ast.reference.AttributionStatus;
import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;
import dev.quill.engine.indexer.ast.reference.ImportDirective;
import dev.quill.engine.indexer.ast.reference.ParsedJavaFileWithReferences;
import dev.quill.engine.indexer.ast.reference.ReferenceCandidate;
import dev.quill.engine.indexer.ast.reference.ReferenceExtractionStatus;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import dev.quill.engine.indexer.symbol.AstToSemanticSymbolMapper;
import dev.quill.engine.indexer.symbol.JavaSymbolIdentityGenerator;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IsolationDeterminismAndBenchmarkTest {

    private static final ParseProvenance PROVENANCE = TreeSitterJavaAstParser.PROVENANCE;

    private final TreeSitterJavaAstParser parser = new TreeSitterJavaAstParser();
    private final AstToSemanticSymbolMapper mapper = new AstToSemanticSymbolMapper();
    private final DeterministicReferenceResolver resolver = new DeterministicReferenceResolver();

    @Test
    void rejectsCrossVersionAndCrossRepositorySymbols() {
        SemanticSymbol sym = sampleTypeSymbol("com.example.A", "A");
        List<VersionedSymbol> mixedVersion = List.of(
                new VersionedSymbol("repo-1", "ver-1", sym),
                new VersionedSymbol("repo-1", "ver-2", sym));
        assertThrows(IllegalArgumentException.class,
                () -> VersionSymbolIndex.build("repo-1", "ver-1", mixedVersion));

        List<VersionedSymbol> mixedRepo = List.of(
                new VersionedSymbol("repo-1", "ver-1", sym),
                new VersionedSymbol("repo-2", "ver-1", sym));
        assertThrows(IllegalArgumentException.class,
                () -> VersionSymbolIndex.build("repo-1", "ver-1", mixedRepo));
    }

    @Test
    void handlesEmptyIndexAndGuaranteesDeterministicRepeatedRuns() {
        String source = """
                package com.example;
                import com.other.Dep;
                public class Demo {
                    private Dep dep;
                    public void run() { dep.go(); }
                }
                """;
        ParsedJavaFileWithReferences parsed = parser.parseWithReferences(
                "Demo.java", null, source.getBytes(StandardCharsets.UTF_8));

        VersionSymbolIndex emptyIndex = VersionSymbolIndex.build("ver-empty", List.of());
        FileResolutionResult emptyRes = resolver.resolve(emptyIndex, parsed.references());
        assertTrue(emptyRes.resolutions().stream()
                .allMatch(r -> r.status() == ResolutionStatus.UNRESOLVED));

        VersionSymbolIndex nonEmptyIndex = VersionSymbolIndex.build(
                "ver-1", mapper.map(parsed.parsedFile()).symbols());
        FileResolutionResult run1 = resolver.resolve(nonEmptyIndex, parsed.references());
        FileResolutionResult run2 = resolver.resolve(nonEmptyIndex, parsed.references());
        assertEquals(run1, run2);
    }

    @Test
    void benchmarksSyntheticLargeRepositoryIndexAndResolutionThroughput() {
        int classCount = 10_000; // 10,000 classes * 5 symbols each = 50,000 symbols
        List<SemanticSymbol> symbols = new ArrayList<>(classCount * 5);
        for (int i = 0; i < classCount; i++) {
            String pkg = "com.example.pkg" + (i % 100);
            String cls = "Service" + i;
            String fqn = pkg + "." + cls;
            String typeKey = "java:v1:CLASS:" + fqn;
            symbols.add(sampleTypeSymbol(fqn, cls));
            symbols.add(sampleFieldSymbol(typeKey, fqn, "repo", "Service" + ((i + 1) % classCount)));
            symbols.add(sampleMethodSymbol(typeKey, fqn, "run", 0));
            symbols.add(sampleMethodSymbol(typeKey, fqn, "process", 1));
            symbols.add(sampleMethodSymbol(typeKey, fqn, "process", 2));
        }

        long buildStart = System.nanoTime();
        VersionSymbolIndex index = VersionSymbolIndex.build("bench-ver", symbols);
        long buildMs = (System.nanoTime() - buildStart) / 1_000_000L;
        assertEquals(50_000, index.size());

        int candidateCount = 100_000;
        List<ReferenceCandidate> candidates = new ArrayList<>(candidateCount);
        SourceSpan span = new SourceSpan(10, 10, 0, 10, 100, 110);
        for (int i = 0; i < candidateCount; i++) {
            int idx = i % classCount;
            String ownerKey = "java:v1:METHOD:com.example.pkg" + (idx % 100) + ".Service" + idx + "#run()";
            candidates.add(new ReferenceCandidate(
                    "Service" + idx + ".java",
                    ownerKey,
                    AttributionStatus.ATTRIBUTED,
                    ReferenceKind.CALL,
                    "process",
                    "repo",
                    1,
                    span,
                    "METHOD_INVOCATION",
                    PROVENANCE));
        }

        ExtractedFileReferences fileRefs = new ExtractedFileReferences(
                "Batch.java",
                null,
                ReferenceExtractionStatus.EXTRACTED,
                "com.example.pkg0",
                List.of(new ImportDirective(
                        "com.example.pkg1.Service1", false, false, span, "import com.example.pkg1.Service1;")),
                candidates,
                0,
                null,
                PROVENANCE);

        long resolveStart = System.nanoTime();
        FileResolutionResult res = resolver.resolve(index, fileRefs);
        long resolveMs = (System.nanoTime() - resolveStart) / 1_000_000L;

        assertEquals(candidateCount, res.summary().totalReferences());
        assertTrue(buildMs < 10_000L, "Index build should complete well under 10s, took " + buildMs + "ms");
        assertTrue(resolveMs < 10_000L, "Resolution should complete well under 10s, took " + resolveMs + "ms");
    }

    private static SemanticSymbol sampleTypeSymbol(String fqn, String simpleName) {
        return new SemanticSymbol(
                "java:v1:CLASS:" + fqn,
                JavaSymbolIdentityGenerator.IDENTITY_VERSION,
                null,
                simpleName + ".java",
                fqn,
                simpleName,
                JavaDeclarationKind.CLASS,
                "class " + simpleName,
                "public",
                List.of("public"),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                1, 10, 0, 100,
                ParseStatus.PARSED,
                PROVENANCE);
    }

    private static SemanticSymbol sampleFieldSymbol(
            String ownerKey, String ownerFqn, String name, String typeName) {
        return new SemanticSymbol(
                "java:v1:FIELD:" + ownerFqn + "#" + name,
                JavaSymbolIdentityGenerator.IDENTITY_VERSION,
                ownerKey,
                ownerFqn + ".java",
                ownerFqn + "#" + name,
                name,
                JavaDeclarationKind.FIELD,
                typeName + " " + name,
                "private",
                List.of("private"),
                List.of(),
                List.of(),
                typeName,
                List.of(),
                List.of(),
                List.of(),
                2, 2, 10, 30,
                ParseStatus.PARSED,
                PROVENANCE);
    }

    private static SemanticSymbol sampleMethodSymbol(
            String ownerKey, String ownerFqn, String name, int arity) {
        String params = arity == 0 ? "" : (arity == 1 ? "String" : "String,int");
        return new SemanticSymbol(
                "java:v1:METHOD:" + ownerFqn + "#" + name + "(" + params + ")",
                JavaSymbolIdentityGenerator.IDENTITY_VERSION,
                ownerKey,
                ownerFqn + ".java",
                ownerFqn + "#" + name,
                name,
                JavaDeclarationKind.METHOD,
                name + "(" + params + ")",
                "public",
                List.of("public"),
                List.of(),
                List.of(),
                "void",
                List.of(),
                List.of(),
                List.of(),
                3, 5, 31, 60,
                ParseStatus.PARSED,
                PROVENANCE);
    }
}
