package dev.quill.engine.indexer.ast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Verifies extraction of Java compilation units, types, fields, methods, constructors,
 * generics, annotations, modifiers, and imports.
 */
class JavaAstDeclarationExtractionTest {

    private final JavaAstParser parser = new TreeSitterJavaAstParser();

    @Test
    void shouldExtractPaymentServiceExampleWithGenericsFieldsMethodsAndNestedInterface() {
        String code = """
                package com.example.payment;

                import java.util.List;
                import static java.util.Collections.*;
                import java.util.UUID;

                @Service
                public class PaymentService<T extends Payment> {

                    @Inject
                    private final PaymentRepository repository;
                    private int first = 1, second = 2;

                    public PaymentService(PaymentRepository repository) {
                        int localInCtor = 0;
                        this.repository = repository;
                    }

                    public PaymentService() {
                    }

                    @Transactional(readOnly = true)
                    public PaymentResponse process(
                            @Valid PaymentRequest request
                    ) throws PaymentException {
                        String localVar = "ignored";
                        return repository.process(request);
                    }

                    public <R> List<R> transform(List<R> values, String... tags) {
                        return values;
                    }

                    public interface Callback {
                        void onComplete();
                    }
                }
                """;

        ParsedJavaFile parsed = parser.parse(
                "src/main/java/com/example/payment/PaymentService.java",
                "hash-1",
                code.getBytes(StandardCharsets.UTF_8));

        assertEquals(ParseStatus.PARSED, parsed.status());
        assertEquals("com.example.payment", parsed.packageName());
        assertEquals(3, parsed.imports().size());
        assertFalse(parsed.imports().get(0).isStatic());
        assertFalse(parsed.imports().get(0).isWildcard());
        assertEquals("java.util.List", parsed.imports().get(0).target());
        assertTrue(parsed.imports().get(1).isStatic());
        assertTrue(parsed.imports().get(1).isWildcard());
        assertEquals("java.util.Collections.*", parsed.imports().get(1).target());

        assertEquals(1, parsed.types().size());
        ExtractedType svc = parsed.types().get(0);
        assertEquals(JavaDeclarationKind.CLASS, svc.kind());
        assertEquals("PaymentService", svc.simpleName());
        assertEquals("com.example.payment.PaymentService", svc.syntacticQualifiedName());
        assertNull(svc.parentSyntacticQualifiedName());
        assertEquals(List.of("T extends Payment"), svc.typeParameters());
        assertEquals(List.of("public"), svc.modifiers());
        assertEquals(List.of("@Service"), svc.annotations());

        // Fields: repository, first, second (local variables excluded)
        assertEquals(3, svc.fields().size());
        assertEquals("repository", svc.fields().get(0).name());
        assertEquals("PaymentRepository", svc.fields().get(0).declaredType());
        assertEquals(List.of("private", "final"), svc.fields().get(0).modifiers());
        assertEquals(List.of("@Inject"), svc.fields().get(0).annotations());
        assertEquals("first", svc.fields().get(1).name());
        assertEquals("int", svc.fields().get(1).declaredType());
        assertEquals("second", svc.fields().get(2).name());
        assertEquals("int", svc.fields().get(2).declaredType());

        // Constructors and methods
        assertEquals(4, svc.methods().size());
        ExtractedMethod ctor1 = svc.methods().get(0);
        assertTrue(ctor1.constructor());
        assertEquals("PaymentService", ctor1.name());
        assertNull(ctor1.returnType());
        assertEquals(1, ctor1.parameters().size());
        assertEquals("repository", ctor1.parameters().get(0).name());

        ExtractedMethod ctor2 = svc.methods().get(1);
        assertTrue(ctor2.constructor());
        assertEquals(0, ctor2.parameters().size());

        ExtractedMethod process = svc.methods().get(2);
        assertFalse(process.constructor());
        assertEquals("process", process.name());
        assertEquals("PaymentResponse", process.returnType());
        assertEquals(List.of("@Transactional(readOnly = true)"), process.annotations());
        assertEquals(List.of("PaymentException"), process.throwsTypes());
        assertEquals(List.of("@Valid"), process.parameters().get(0).annotations());

        ExtractedMethod transform = svc.methods().get(3);
        assertEquals(List.of("R"), transform.typeParameters());
        assertEquals("List<R>", transform.returnType());
        assertTrue(transform.parameters().get(1).varargs());
        assertEquals("tags", transform.parameters().get(1).name());

        // Nested interface
        assertEquals(1, svc.nestedTypes().size());
        ExtractedType callback = svc.nestedTypes().get(0);
        assertEquals(JavaDeclarationKind.INTERFACE, callback.kind());
        assertEquals("Callback", callback.simpleName());
        assertEquals("com.example.payment.PaymentService.Callback", callback.syntacticQualifiedName());
        assertEquals("com.example.payment.PaymentService", callback.parentSyntacticQualifiedName());
        assertEquals(1, callback.methods().size());
        assertEquals("onComplete", callback.methods().get(0).name());

        // Defensive immutability
        assertThrows(UnsupportedOperationException.class, () -> parsed.types().add(svc));
        assertThrows(UnsupportedOperationException.class, () -> svc.fields().clear());
    }

    @Test
    void shouldExtractInterfaceEnumRecordAnnotationAndNestedClass() {
        String code = """
                package dev.quill.types;

                import java.io.Serializable;
                import java.util.Map;

                public interface Repo<K, V extends Map<String, List<K>>> extends BaseRepo<K>, Marker {
                    V find(K id);
                }

                public enum Status implements Serializable {
                    OPEN, CLOSED;
                    public boolean isTerminal() { return this == CLOSED; }
                }

                public record Point(int x, int y) implements Serializable {
                    public Point {
                        if (x < 0) throw new IllegalArgumentException();
                    }
                    public static class Builder {}
                }

                public @interface AuditLog {
                    String value() default "";
                }

                public abstract class AbstractHandler extends BaseHandler {
                    public abstract void handle();
                }
                """;

        ParsedJavaFile parsed = parser.parse("Types.java", "h2", code.getBytes(StandardCharsets.UTF_8));
        assertEquals(ParseStatus.PARSED, parsed.status());
        assertEquals(5, parsed.types().size());

        ExtractedType iface = parsed.types().get(0);
        assertEquals(JavaDeclarationKind.INTERFACE, iface.kind());
        assertEquals(List.of("K", "V extends Map<String, List<K>>"), iface.typeParameters());
        assertEquals(List.of("BaseRepo<K>", "Marker"), iface.extendsTypes());
        assertEquals(1, iface.methods().size());

        ExtractedType enm = parsed.types().get(1);
        assertEquals(JavaDeclarationKind.ENUM, enm.kind());
        assertEquals(List.of("Serializable"), enm.implementsTypes());
        assertEquals(1, enm.methods().size());
        assertEquals("isTerminal", enm.methods().get(0).name());

        ExtractedType rec = parsed.types().get(2);
        assertEquals(JavaDeclarationKind.RECORD, rec.kind());
        assertEquals(List.of("Serializable"), rec.implementsTypes());
        assertEquals(1, rec.methods().size());
        assertTrue(rec.methods().get(0).constructor());
        assertEquals("Point", rec.methods().get(0).name());
        assertEquals(1, rec.nestedTypes().size());
        assertEquals(JavaDeclarationKind.CLASS, rec.nestedTypes().get(0).kind());
        assertEquals("dev.quill.types.Point.Builder", rec.nestedTypes().get(0).syntacticQualifiedName());

        ExtractedType ann = parsed.types().get(3);
        assertEquals(JavaDeclarationKind.ANNOTATION, ann.kind());
        assertEquals("AuditLog", ann.simpleName());
        assertEquals(1, ann.methods().size());
        assertEquals("value", ann.methods().get(0).name());

        ExtractedType abs = parsed.types().get(4);
        assertEquals(JavaDeclarationKind.CLASS, abs.kind());
        assertEquals(List.of("BaseHandler"), abs.extendsTypes());
        assertTrue(abs.modifiers().contains("abstract"));
        assertTrue(abs.methods().get(0).modifiers().contains("abstract"));
    }
}
