package dev.quill.engine.indexer.ast.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class TypeAndMemberReferenceTest {

    private final TreeSitterJavaAstParser parser = new TreeSitterJavaAstParser();

    @Test
    void extractsTypeRelationshipsAcrossClassInterfaceEnumRecordAndAnnotation() {
        String source = """
                package com.example;

                @Service
                public class PaymentService<T extends Payment>
                        extends BaseService<T>
                        implements PaymentProcessor, Auditable {

                    public interface Callback extends Closeable {}

                    public enum Mode implements Named { FAST }

                    public record Receipt(OrderId id, Money amount) implements Serializable {}

                    public @interface Audited {
                        String value();
                    }

                    public void run() throws PaymentException, IOException {}
                }
                """;

        ExtractedFileReferences refs = parser.extractReferences(
                "PaymentService.java", null, source.getBytes(StandardCharsets.UTF_8));
        List<ReferenceCandidate> candidates = refs.candidates();

        assertTrue(hasCandidate(candidates, ReferenceKind.ANNOTATION, "Service",
                "java:v1:CLASS:com.example.PaymentService"));
        assertTrue(hasCandidate(candidates, ReferenceKind.TYPE_REF, "Payment",
                "java:v1:CLASS:com.example.PaymentService"));
        assertTrue(hasCandidate(candidates, ReferenceKind.EXTENDS, "BaseService",
                "java:v1:CLASS:com.example.PaymentService"));
        assertTrue(hasCandidate(candidates, ReferenceKind.IMPLEMENTS, "PaymentProcessor",
                "java:v1:CLASS:com.example.PaymentService"));
        assertTrue(hasCandidate(candidates, ReferenceKind.IMPLEMENTS, "Auditable",
                "java:v1:CLASS:com.example.PaymentService"));
        assertTrue(hasCandidate(candidates, ReferenceKind.EXTENDS, "Closeable",
                "java:v1:INTERFACE:com.example.PaymentService.Callback"));
        assertTrue(hasCandidate(candidates, ReferenceKind.IMPLEMENTS, "Named",
                "java:v1:ENUM:com.example.PaymentService.Mode"));
        assertTrue(hasCandidate(candidates, ReferenceKind.IMPLEMENTS, "Serializable",
                "java:v1:RECORD:com.example.PaymentService.Receipt"));
        assertTrue(hasCandidate(candidates, ReferenceKind.TYPE_REF, "OrderId",
                "java:v1:RECORD:com.example.PaymentService.Receipt"));
        assertTrue(hasCandidate(candidates, ReferenceKind.TYPE_REF, "Money",
                "java:v1:RECORD:com.example.PaymentService.Receipt"));
        assertTrue(hasCandidate(candidates, ReferenceKind.TYPE_REF, "String",
                "java:v1:METHOD:com.example.PaymentService.Audited#value()"));
        assertTrue(hasCandidate(candidates, ReferenceKind.THROWS, "PaymentException",
                "java:v1:METHOD:com.example.PaymentService#run()"));
        assertTrue(hasCandidate(candidates, ReferenceKind.THROWS, "IOException",
                "java:v1:METHOD:com.example.PaymentService#run()"));

        // Type parameter T must not be emitted as a TYPE_REF candidate
        assertFalse(candidates.stream().anyMatch(
                c -> c.referenceKind() == ReferenceKind.TYPE_REF && "T".equals(c.candidateTargetName())));
    }

    @Test
    void extractsGeneralTypeReferencesWithoutDuplicatesAndExcludesTypeVariables() {
        String source = """
                package com.example;

                public class GenericsSample {
                    private Map<String, List<PaymentItem[]>> matrix;

                    public GenericsSample(PaymentConfig config) {}

                    public <R extends PaymentRequest> List<R> transform(R input, java.util.Set<AuditTag> tags) {
                        LocalHelper[] helpers = new LocalHelper[0];
                        return null;
                    }
                }
                """;

        ExtractedFileReferences refs = parser.extractReferences(
                "GenericsSample.java", null, source.getBytes(StandardCharsets.UTF_8));
        List<ReferenceCandidate> typeRefs = refs.candidates().stream()
                .filter(c -> c.referenceKind() == ReferenceKind.TYPE_REF)
                .toList();

        List<String> names = typeRefs.stream().map(ReferenceCandidate::candidateTargetName).toList();
        assertEquals(List.of(
                "Map", "String", "List", "PaymentItem",
                "PaymentConfig",
                "PaymentRequest", "List", "java.util.Set", "AuditTag",
                "LocalHelper", "LocalHelper"),
                names);
        assertFalse(names.contains("R"));
    }

    @Test
    void extractsInvocationsConstructorCallsAndMethodReferencesWithArity() {
        String source = """
                package com.example;

                public class Caller extends BaseCaller {
                    public Caller() {
                        this(1);
                    }

                    public Caller(int x) {
                        super(x, "ok");
                    }

                    public void execute(PaymentRepository repository, Payment payment) {
                        helper();
                        repository.save(payment);
                        repository.save(payment, true);
                        this.validate(payment);
                        super.process(payment);
                        PaymentService svc = new PaymentService(repository);
                        Runnable r1 = PaymentService::create;
                        Runnable r2 = repository::save;
                        Supplier<PaymentService> r3 = PaymentService::new;
                    }
                }
                """;

        ExtractedFileReferences refs = parser.extractReferences(
                "Caller.java", null, source.getBytes(StandardCharsets.UTF_8));
        List<ReferenceCandidate> cands = refs.candidates();

        String ctor0 = "java:v1:CONSTRUCTOR:com.example.Caller#<init>()";
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CONSTRUCTOR_CALL
                && "this".equals(c.candidateTargetName()) && Integer.valueOf(1).equals(c.arity())
                && ctor0.equals(c.enclosingSymbolKey())));

        String ctor1 = "java:v1:CONSTRUCTOR:com.example.Caller#<init>(int)";
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CONSTRUCTOR_CALL
                && "super".equals(c.candidateTargetName()) && Integer.valueOf(2).equals(c.arity())
                && ctor1.equals(c.enclosingSymbolKey())));

        String execKey = "java:v1:METHOD:com.example.Caller#execute(PaymentRepository,Payment)";
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CALL
                && "helper".equals(c.candidateTargetName()) && c.qualifierName() == null
                && Integer.valueOf(0).equals(c.arity()) && execKey.equals(c.enclosingSymbolKey())));
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CALL
                && "save".equals(c.candidateTargetName()) && "repository".equals(c.qualifierName())
                && Integer.valueOf(1).equals(c.arity())));
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CALL
                && "save".equals(c.candidateTargetName()) && "repository".equals(c.qualifierName())
                && Integer.valueOf(2).equals(c.arity())));
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CALL
                && "validate".equals(c.candidateTargetName()) && "this".equals(c.qualifierName())
                && Integer.valueOf(1).equals(c.arity())));
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CALL
                && "process".equals(c.candidateTargetName()) && "super".equals(c.qualifierName())
                && Integer.valueOf(1).equals(c.arity())));
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.CONSTRUCTOR_CALL
                && "PaymentService".equals(c.candidateTargetName()) && Integer.valueOf(1).equals(c.arity())));

        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.METHOD_REF
                && "create".equals(c.candidateTargetName()) && "PaymentService".equals(c.qualifierName())
                && "METHOD_REF".equals(c.syntacticContext()) && c.arity() == null));
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.METHOD_REF
                && "save".equals(c.candidateTargetName()) && "repository".equals(c.qualifierName())
                && "METHOD_REF".equals(c.syntacticContext())));
        assertTrue(cands.stream().anyMatch(c -> c.referenceKind() == ReferenceKind.METHOD_REF
                && "new".equals(c.candidateTargetName()) && "PaymentService".equals(c.qualifierName())
                && "CONSTRUCTOR_REF".equals(c.syntacticContext())));
    }

    @Test
    void extractsFieldAccessesWithoutFalsePositivesFromIdentifiers() {
        String source = """
                package com.example;

                public class FieldSample extends BaseFieldSample {
                    private String status;

                    public String read(Payment payment) {
                        int localVar = 42;
                        String a = this.status;
                        String b = payment.currency;
                        int c = PaymentConstants.DEFAULT_CURRENCY;
                        String d = super.value;
                        String e = payment.nested.code;
                        return localVar + a + b + c + d + e;
                    }
                }
                """;

        ExtractedFileReferences refs = parser.extractReferences(
                "FieldSample.java", null, source.getBytes(StandardCharsets.UTF_8));
        List<ReferenceCandidate> fieldAccesses = refs.candidates().stream()
                .filter(c -> c.referenceKind() == ReferenceKind.FIELD_ACCESS)
                .toList();

        assertEquals(6, fieldAccesses.size());
        assertEquals("status", fieldAccesses.get(0).candidateTargetName());
        assertEquals("this", fieldAccesses.get(0).qualifierName());

        assertEquals("currency", fieldAccesses.get(1).candidateTargetName());
        assertEquals("payment", fieldAccesses.get(1).qualifierName());

        assertEquals("DEFAULT_CURRENCY", fieldAccesses.get(2).candidateTargetName());
        assertEquals("PaymentConstants", fieldAccesses.get(2).qualifierName());

        assertEquals("value", fieldAccesses.get(3).candidateTargetName());
        assertEquals("super", fieldAccesses.get(3).qualifierName());

        assertEquals("code", fieldAccesses.get(4).candidateTargetName());
        assertEquals("payment.nested", fieldAccesses.get(4).qualifierName());

        assertEquals("nested", fieldAccesses.get(5).candidateTargetName());
        assertEquals("payment", fieldAccesses.get(5).qualifierName());

        assertNull(fieldAccesses.get(0).arity());
        assertFalse(fieldAccesses.stream().anyMatch(f -> "localVar".equals(f.candidateTargetName())));
    }

    private static boolean hasCandidate(
            List<ReferenceCandidate> candidates,
            ReferenceKind kind,
            String target,
            String ownerKey) {
        return candidates.stream().anyMatch(c -> c.referenceKind() == kind
                && target.equals(c.candidateTargetName())
                && ownerKey.equals(c.enclosingSymbolKey()));
    }
}
