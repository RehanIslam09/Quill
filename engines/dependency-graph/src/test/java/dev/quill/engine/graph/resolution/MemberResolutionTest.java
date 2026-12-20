package dev.quill.engine.graph.resolution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.quill.engine.indexer.ast.ParsedJavaFile;
import dev.quill.engine.indexer.ast.reference.ParsedJavaFileWithReferences;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import dev.quill.engine.indexer.symbol.AstToSemanticSymbolMapper;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MemberResolutionTest {

    private final TreeSitterJavaAstParser parser = new TreeSitterJavaAstParser();
    private final AstToSemanticSymbolMapper mapper = new AstToSemanticSymbolMapper();
    private final DeterministicReferenceResolver resolver = new DeterministicReferenceResolver();

    @Test
    void resolvesMethodsConstructorsFieldsInheritanceAndMarksSameArityOverloadsAmbiguous() {
        List<SemanticSymbol> symbols = new ArrayList<>();
        symbols.addAll(mapSymbols("BaseProcessor.java", """
                package com.example;
                public class BaseProcessor {
                    protected String baseField;
                    public BaseProcessor(int x) {}
                    protected void baseWork() {}
                }
                """));
        symbols.addAll(mapSymbols("PaymentRepository.java", """
                package com.example;
                public class PaymentRepository {
                    public PaymentRepository(String url) {}
                    public void save(String id) {}
                    public void save(String id, boolean flag) {}
                    public void overload(String a) {}
                    public void overload(Integer a) {}
                }
                """));
        symbols.addAll(mapSymbols("StaticHelpers.java", """
                package com.example;
                public class StaticHelpers {
                    public static void audit(String msg) {}
                }
                """));

        String serviceSource = """
                package com.example;

                import static com.example.StaticHelpers.audit;

                public class PaymentService extends BaseProcessor {
                    private final PaymentRepository repository;
                    private String status;

                    public PaymentService(PaymentRepository repository) {
                        super(42);
                        this.repository = repository;
                    }

                    public void process(String unknownLocal) {
                        localMethod();
                        this.localMethod();
                        super.baseWork();
                        repository.save("id1");
                        repository.save("id1", true);
                        repository.overload("x");
                        audit("ok");
                        new PaymentRepository("jdbc:pg");
                        String s1 = this.status;
                        String s2 = super.baseField;
                        unknownLocal.toString();
                    }

                    private void localMethod() {}
                }
                """;

        ParsedJavaFileWithReferences serviceParsed = parser.parseWithReferences(
                "PaymentService.java", null, serviceSource.getBytes(StandardCharsets.UTF_8));
        symbols.addAll(mapper.map(serviceParsed.parsedFile()).symbols());

        VersionSymbolIndex index = VersionSymbolIndex.build("ver-1", symbols);
        FileResolutionResult result = resolver.resolve(index, serviceParsed.references());

        // super(42) -> BaseProcessor(int)
        ReferenceResolution superCtor = find(result, ReferenceKind.CONSTRUCTOR_CALL, "super", 1);
        assertEquals(ResolutionStatus.RESOLVED, superCtor.status());
        assertEquals(ResolutionMethod.CONSTRUCTOR_LOOKUP, superCtor.resolutionMethod());
        assertEquals("java:v1:CONSTRUCTOR:com.example.BaseProcessor#<init>(int)",
                superCtor.resolvedTargetSymbolKey());

        // new PaymentRepository("jdbc:pg")
        ReferenceResolution newRepo = find(result, ReferenceKind.CONSTRUCTOR_CALL, "PaymentRepository", 1);
        assertEquals(ResolutionStatus.RESOLVED, newRepo.status());
        assertEquals("java:v1:CONSTRUCTOR:com.example.PaymentRepository#<init>(String)",
                newRepo.resolvedTargetSymbolKey());

        // localMethod() and this.localMethod()
        List<ReferenceResolution> localCalls = result.resolutions().stream()
                .filter(r -> r.referenceKind() == ReferenceKind.CALL && "localMethod".equals(r.candidateTargetName()))
                .toList();
        assertEquals(2, localCalls.size());
        for (ReferenceResolution r : localCalls) {
            assertEquals(ResolutionStatus.RESOLVED, r.status());
            assertEquals("java:v1:METHOD:com.example.PaymentService#localMethod()", r.resolvedTargetSymbolKey());
        }

        // super.baseWork()
        ReferenceResolution superCall = find(result, ReferenceKind.CALL, "baseWork", 0);
        assertEquals(ResolutionStatus.RESOLVED, superCall.status());
        assertEquals(ResolutionMethod.INHERITANCE_LOOKUP, superCall.resolutionMethod());
        assertEquals("java:v1:METHOD:com.example.BaseProcessor#baseWork()", superCall.resolvedTargetSymbolKey());

        // repository.save(1) and repository.save(2)
        ReferenceResolution save1 = find(result, ReferenceKind.CALL, "save", 1);
        assertEquals(ResolutionStatus.RESOLVED, save1.status());
        assertEquals(ResolutionMethod.RECEIVER_FIELD_TYPE_LOOKUP, save1.resolutionMethod());
        assertEquals("java:v1:METHOD:com.example.PaymentRepository#save(String)", save1.resolvedTargetSymbolKey());

        ReferenceResolution save2 = find(result, ReferenceKind.CALL, "save", 2);
        assertEquals(ResolutionStatus.RESOLVED, save2.status());
        assertEquals("java:v1:METHOD:com.example.PaymentRepository#save(String,boolean)",
                save2.resolvedTargetSymbolKey());

        // repository.overload("x") -> same-arity overload must be AMBIGUOUS
        ReferenceResolution overload = find(result, ReferenceKind.CALL, "overload", 1);
        assertEquals(ResolutionStatus.AMBIGUOUS, overload.status());
        assertNull(overload.resolvedTargetSymbolKey());
        assertEquals(List.of(
                "java:v1:METHOD:com.example.PaymentRepository#overload(Integer)",
                "java:v1:METHOD:com.example.PaymentRepository#overload(String)"),
                overload.candidateTargetSymbolKeys());

        // static import audit("ok")
        ReferenceResolution staticAudit = find(result, ReferenceKind.CALL, "audit", 1);
        assertEquals(ResolutionStatus.RESOLVED, staticAudit.status());
        assertEquals(ResolutionMethod.STATIC_IMPORT, staticAudit.resolutionMethod());
        assertEquals("java:v1:METHOD:com.example.StaticHelpers#audit(String)",
                staticAudit.resolvedTargetSymbolKey());

        // this.status and super.baseField
        ReferenceResolution thisField = find(result, ReferenceKind.FIELD_ACCESS, "status", null);
        assertEquals(ResolutionStatus.RESOLVED, thisField.status());
        assertEquals("java:v1:FIELD:com.example.PaymentService#status", thisField.resolvedTargetSymbolKey());

        ReferenceResolution superField = find(result, ReferenceKind.FIELD_ACCESS, "baseField", null);
        assertEquals(ResolutionStatus.RESOLVED, superField.status());
        assertEquals(ResolutionMethod.INHERITANCE_LOOKUP, superField.resolutionMethod());
        assertEquals("java:v1:FIELD:com.example.BaseProcessor#baseField", superField.resolvedTargetSymbolKey());

        // unknownLocal.toString() -> UNRESOLVED
        ReferenceResolution unknown = find(result, ReferenceKind.CALL, "toString", 0);
        assertEquals(ResolutionStatus.UNRESOLVED, unknown.status());
        assertNull(unknown.resolvedTargetSymbolKey());
    }

    private List<SemanticSymbol> mapSymbols(String path, String source) {
        ParsedJavaFile parsed = parser.parse(path, null, source.getBytes(StandardCharsets.UTF_8));
        return mapper.map(parsed).symbols();
    }

    private static ReferenceResolution find(
            FileResolutionResult result, ReferenceKind kind, String target, Integer arity) {
        return result.resolutions().stream()
                .filter(r -> r.referenceKind() == kind
                        && target.equals(r.candidateTargetName())
                        && (arity == null ? r.arity() == null : arity.equals(r.arity())))
                .findFirst()
                .orElseThrow();
    }
}
