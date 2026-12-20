package dev.quill.engine.indexer.symbol;

import dev.quill.engine.indexer.ast.ExtractedField;
import dev.quill.engine.indexer.ast.ExtractedMethod;
import dev.quill.engine.indexer.ast.ExtractedParameter;
import dev.quill.engine.indexer.ast.ExtractedType;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Deterministic, line-number-independent symbol identity generator implementing
 * scheme {@value #IDENTITY_VERSION}.
 *
 * <p>Examples:
 * <ul>
 *   <li>Type: {@code java:v1:CLASS:com.example.PaymentService}</li>
 *   <li>Nested interface: {@code java:v1:INTERFACE:com.example.PaymentService.Callback}</li>
 *   <li>Field: {@code java:v1:FIELD:com.example.PaymentService#status}</li>
 *   <li>Constructor: {@code java:v1:CONSTRUCTOR:com.example.PaymentService#<init>(PaymentRepository)}</li>
 *   <li>Overloaded method: {@code java:v1:METHOD:com.example.PaymentService#process(String)}</li>
 * </ul>
 */
public final class JavaSymbolIdentityGenerator {

    public static final String IDENTITY_VERSION = "quill-java-sym-v1";
    private static final String PREFIX = "java:v1:";

    private JavaSymbolIdentityGenerator() {
    }

    public static String typeKey(ExtractedType type) {
        return PREFIX + type.kind().name() + ":" + type.syntacticQualifiedName();
    }

    public static String fieldKey(String ownerQualifiedName, ExtractedField field) {
        return PREFIX + "FIELD:" + ownerQualifiedName + "#" + field.name();
    }

    public static String methodKey(String ownerQualifiedName, ExtractedMethod method) {
        String params = formatParameterTypeList(method.parameters());
        if (method.constructor()) {
            return PREFIX + "CONSTRUCTOR:" + ownerQualifiedName + "#<init>(" + params + ")";
        }
        return PREFIX + "METHOD:" + ownerQualifiedName + "#" + method.name() + "(" + params + ")";
    }

    public static String canonicalTypeSignature(ExtractedType type) {
        StringBuilder sb = new StringBuilder();
        sb.append(type.kind().name().toLowerCase()).append(' ').append(type.simpleName());
        if (!type.typeParameters().isEmpty()) {
            sb.append('<').append(String.join(", ", type.typeParameters())).append('>');
        }
        if (!type.extendsTypes().isEmpty()) {
            sb.append(" extends ").append(String.join(", ", type.extendsTypes()));
        }
        if (!type.implementsTypes().isEmpty()) {
            sb.append(" implements ").append(String.join(", ", type.implementsTypes()));
        }
        return sb.toString();
    }

    public static String canonicalFieldSignature(ExtractedField field) {
        return normalizeType(field.declaredType()) + " " + field.name();
    }

    public static String canonicalMethodSignature(ExtractedMethod method) {
        StringBuilder sb = new StringBuilder();
        if (!method.typeParameters().isEmpty()) {
            sb.append('<').append(String.join(", ", method.typeParameters())).append("> ");
        }
        if (!method.constructor() && method.returnType() != null) {
            sb.append(normalizeType(method.returnType())).append(' ');
        }
        sb.append(method.name()).append('(');
        sb.append(formatParameterTypeList(method.parameters()));
        sb.append(')');
        if (!method.throwsTypes().isEmpty()) {
            sb.append(" throws ").append(String.join(", ", method.throwsTypes()));
        }
        return sb.toString();
    }

    public static String extractVisibility(List<String> modifiers) {
        for (String m : modifiers) {
            if ("public".equals(m) || "protected".equals(m) || "private".equals(m)) {
                return m;
            }
        }
        return "package-private";
    }

    private static String formatParameterTypeList(List<ExtractedParameter> parameters) {
        return parameters.stream()
                .map(p -> normalizeType(p.declaredType()))
                .collect(Collectors.joining(","));
    }

    static String normalizeType(String rawType) {
        return rawType == null ? "" : rawType.trim().replaceAll("\\s+", " ")
                .replace(" ,", ",").replace(", ", ",")
                .replace(" <", "<").replace("< ", "<").replace(" >", ">");
    }
}
