package dev.quill.engine.indexer.ast.treesitter;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.ast.BatchFileOutcome;
import dev.quill.engine.indexer.ast.ExtractedField;
import dev.quill.engine.indexer.ast.ExtractedMethod;
import dev.quill.engine.indexer.ast.ExtractedParameter;
import dev.quill.engine.indexer.ast.ExtractedType;
import dev.quill.engine.indexer.ast.ImportDeclaration;
import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.SourceSpan;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import org.treesitter.TSNode;

/**
 * Traverses a Tree-sitter Java CST in deterministic source order to extract
 * package, imports, types, fields, methods, and constructors without retaining native nodes.
 */
final class TreeSitterJavaVisitor {

    static final Set<String> TYPE_NODES = Set.of(
            "class_declaration",
            "interface_declaration",
            "enum_declaration",
            "record_declaration",
            "annotation_type_declaration"
    );

    static final Set<String> ANNOTATION_NODES = Set.of(
            "marker_annotation",
            "annotation"
    );

    static final class ExtractionLimitException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final BatchFileOutcome outcome;
        private final String errorCategory;

        ExtractionLimitException(BatchFileOutcome outcome, String errorCategory, String message) {
            super(message);
            this.outcome = outcome;
            this.errorCategory = errorCategory;
        }

        BatchFileOutcome outcome() {
            return outcome;
        }

        String errorCategory() {
            return errorCategory;
        }
    }

    private final byte[] parseBytes;
    private final int bomOffset;
    private final int originalLength;
    private final int maxTraversalDepth;
    private final int maxDeclarationsPerFile;
    private final long deadlineNanos;
    private final BatchCancellationToken cancellationToken;
    private int declarationCount;

    TreeSitterJavaVisitor(byte[] parseBytes, int bomOffset, int originalLength) {
        this(parseBytes, bomOffset, originalLength, Integer.MAX_VALUE, Integer.MAX_VALUE,
                Long.MAX_VALUE, new BatchCancellationToken());
    }

    TreeSitterJavaVisitor(
            byte[] parseBytes,
            int bomOffset,
            int originalLength,
            int maxTraversalDepth,
            int maxDeclarationsPerFile,
            long deadlineNanos,
            BatchCancellationToken cancellationToken) {
        this.parseBytes = parseBytes;
        this.bomOffset = bomOffset;
        this.originalLength = originalLength;
        this.maxTraversalDepth = maxTraversalDepth;
        this.maxDeclarationsPerFile = maxDeclarationsPerFile;
        this.deadlineNanos = deadlineNanos;
        this.cancellationToken = cancellationToken;
    }

    String extractPackageName(TSNode root) {
        int count = root.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = root.getNamedChild(i);
            if ("package_declaration".equals(child.getType())) {
                for (int j = 0; j < child.getNamedChildCount(); j++) {
                    TSNode nameNode = child.getNamedChild(j);
                    String type = nameNode.getType();
                    if ("scoped_identifier".equals(type) || "identifier".equals(type)) {
                        String text = sliceText(nameNode).trim();
                        return text.isEmpty() ? null : text;
                    }
                }
            }
        }
        return null;
    }

    List<ImportDeclaration> extractImports(TSNode root) {
        List<ImportDeclaration> imports = new ArrayList<>();
        int count = root.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = root.getNamedChild(i);
            if ("import_declaration".equals(child.getType())) {
                ImportDeclaration imp = parseImport(child);
                if (imp != null) {
                    imports.add(imp);
                }
            }
        }
        return imports;
    }

    List<ExtractedType> extractTopLevelTypes(TSNode root, String packageName) {
        List<ExtractedType> types = new ArrayList<>();
        int count = root.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            checkBudget();
            TSNode child = root.getNamedChild(i);
            if (TYPE_NODES.contains(child.getType())) {
                ExtractedType extracted = extractType(child, packageName, null, 1);
                if (extracted != null) {
                    types.add(extracted);
                }
            }
        }
        return types;
    }

    int countSyntaxErrors(TSNode root) {
        if (root == null || root.isNull() || !root.hasError()) {
            return 0;
        }
        int errors = 0;
        Deque<TSNode> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            checkBudget();
            TSNode node = stack.pop();
            if (!node.hasError()) {
                continue;
            }
            if (node.isError() || node.isMissing()) {
                errors++;
            }
            int total = node.getChildCount();
            for (int i = total - 1; i >= 0; i--) {
                stack.push(node.getChild(i));
            }
        }
        return errors;
    }

    private ImportDeclaration parseImport(TSNode node) {
        boolean isStatic = false;
        int totalChildren = node.getChildCount();
        for (int i = 0; i < totalChildren; i++) {
            TSNode ch = node.getChild(i);
            if (!ch.isNamed() && "static".equals(sliceText(ch))) {
                isStatic = true;
                break;
            }
        }

        String baseTarget = null;
        boolean isWildcard = false;
        int namedCount = node.getNamedChildCount();
        for (int i = 0; i < namedCount; i++) {
            TSNode ch = node.getNamedChild(i);
            String type = ch.getType();
            if ("scoped_identifier".equals(type) || "identifier".equals(type)) {
                baseTarget = sliceText(ch).trim();
            } else if ("asterisk".equals(type)) {
                isWildcard = true;
            }
        }
        if (baseTarget == null || baseTarget.isBlank()) {
            return null;
        }
        String target = isWildcard ? baseTarget + ".*" : baseTarget;
        return new ImportDeclaration(target, isStatic, isWildcard, toSpan(node));
    }

    private ExtractedType extractType(
            TSNode typeNode, String packageName, String parentQualifiedName, int depth) {
        checkBudget();
        if (depth > maxTraversalDepth) {
            throw new ExtractionLimitException(
                    BatchFileOutcome.SKIPPED_DEPTH_LIMIT,
                    "MAX_TRAVERSAL_DEPTH",
                    "Exceeded maxTraversalDepth=" + maxTraversalDepth);
        }
        TSNode nameNode = typeNode.getChildByFieldName("name");
        if (nameNode == null || nameNode.isNull() || nameNode.isMissing()) {
            return null;
        }
        String simpleName = sliceText(nameNode).trim();
        if (simpleName.isEmpty()) {
            return null;
        }
        incrementDeclarations();

        JavaDeclarationKind kind = mapTypeKind(typeNode.getType());
        String qualifiedName = parentQualifiedName != null
                ? parentQualifiedName + "." + simpleName
                : (packageName != null ? packageName + "." + simpleName : simpleName);

        ModifiersAndAnnotations modAnn = extractModifiersAndAnnotations(typeNode);
        List<String> typeParams = extractTypeParameters(typeNode);
        List<String> extendsTypes = extractExtends(typeNode);
        List<String> implementsTypes = extractImplements(typeNode);

        List<ExtractedField> fields = new ArrayList<>();
        List<ExtractedMethod> methods = new ArrayList<>();
        List<ExtractedType> nestedTypes = new ArrayList<>();

        TSNode bodyNode = findTypeBody(typeNode);
        if (bodyNode != null && !bodyNode.isNull()) {
            extractBodyMembers(bodyNode, packageName, qualifiedName, depth, fields, methods, nestedTypes);
        }

        return new ExtractedType(
                kind,
                simpleName,
                qualifiedName,
                parentQualifiedName,
                typeParams,
                extendsTypes,
                implementsTypes,
                modAnn.modifiers(),
                modAnn.annotations(),
                fields,
                methods,
                nestedTypes,
                toSpan(typeNode));
    }

    private void extractBodyMembers(
            TSNode bodyNode,
            String packageName,
            String ownerQualifiedName,
            int depth,
            List<ExtractedField> fields,
            List<ExtractedMethod> methods,
            List<ExtractedType> nestedTypes) {
        int count = bodyNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            checkBudget();
            TSNode member = bodyNode.getNamedChild(i);
            String type = member.getType();
            if ("enum_body_declarations".equals(type)) {
                extractBodyMembers(member, packageName, ownerQualifiedName, depth, fields, methods, nestedTypes);
            } else if ("field_declaration".equals(type)) {
                extractFields(member, fields);
            } else if ("method_declaration".equals(type)) {
                ExtractedMethod method = extractMethod(member, false);
                if (method != null) {
                    methods.add(method);
                }
            } else if ("constructor_declaration".equals(type) || "compact_constructor_declaration".equals(type)) {
                ExtractedMethod ctor = extractMethod(member, true);
                if (ctor != null) {
                    methods.add(ctor);
                }
            } else if ("annotation_type_element_declaration".equals(type)) {
                ExtractedMethod elem = extractAnnotationElement(member);
                if (elem != null) {
                    methods.add(elem);
                }
            } else if (TYPE_NODES.contains(type)) {
                ExtractedType nested = extractType(member, packageName, ownerQualifiedName, depth + 1);
                if (nested != null) {
                    nestedTypes.add(nested);
                }
            }
        }
    }

    private void extractFields(TSNode fieldNode, List<ExtractedField> out) {
        TSNode typeNode = fieldNode.getChildByFieldName("type");
        if (typeNode == null || typeNode.isNull() || typeNode.isMissing()) {
            return;
        }
        String declaredType = normalizeWhitespace(sliceText(typeNode));
        if (declaredType.isEmpty()) {
            return;
        }
        ModifiersAndAnnotations modAnn = extractModifiersAndAnnotations(fieldNode);
        SourceSpan span = toSpan(fieldNode);

        int count = fieldNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode ch = fieldNode.getNamedChild(i);
            if ("variable_declarator".equals(ch.getType())) {
                TSNode nameNode = ch.getChildByFieldName("name");
                if (nameNode != null && !nameNode.isNull() && !nameNode.isMissing()) {
                    String name = sliceText(nameNode).trim();
                    if (!name.isEmpty()) {
                        incrementDeclarations();
                        out.add(new ExtractedField(
                                name, declaredType, modAnn.modifiers(), modAnn.annotations(), span));
                    }
                }
            }
        }
    }

    private ExtractedMethod extractMethod(TSNode methodNode, boolean constructor) {
        TSNode nameNode = methodNode.getChildByFieldName("name");
        if (nameNode == null || nameNode.isNull() || nameNode.isMissing()) {
            return null;
        }
        String name = sliceText(nameNode).trim();
        if (name.isEmpty()) {
            return null;
        }

        String returnType = null;
        if (!constructor) {
            TSNode typeNode = methodNode.getChildByFieldName("type");
            if (typeNode == null || typeNode.isNull() || typeNode.isMissing()) {
                return null;
            }
            returnType = normalizeWhitespace(sliceText(typeNode));
            if (returnType.isEmpty()) {
                return null;
            }
        }

        ModifiersAndAnnotations modAnn = extractModifiersAndAnnotations(methodNode);
        List<String> typeParams = extractTypeParameters(methodNode);
        List<ExtractedParameter> params = extractParameters(methodNode.getChildByFieldName("parameters"));
        List<String> throwsTypes = extractThrows(methodNode);
        incrementDeclarations();

        return new ExtractedMethod(
                name,
                constructor,
                returnType,
                typeParams,
                params,
                throwsTypes,
                modAnn.modifiers(),
                modAnn.annotations(),
                toSpan(methodNode));
    }

    private ExtractedMethod extractAnnotationElement(TSNode elemNode) {
        TSNode nameNode = elemNode.getChildByFieldName("name");
        TSNode typeNode = elemNode.getChildByFieldName("type");
        if (nameNode == null || nameNode.isNull() || typeNode == null || typeNode.isNull()) {
            return null;
        }
        String name = sliceText(nameNode).trim();
        String returnType = normalizeWhitespace(sliceText(typeNode));
        if (name.isEmpty() || returnType.isEmpty()) {
            return null;
        }
        ModifiersAndAnnotations modAnn = extractModifiersAndAnnotations(elemNode);
        incrementDeclarations();
        return new ExtractedMethod(
                name,
                false,
                returnType,
                List.of(),
                List.of(),
                List.of(),
                modAnn.modifiers(),
                modAnn.annotations(),
                toSpan(elemNode));
    }

    List<ExtractedParameter> extractParameters(TSNode paramsNode) {
        if (paramsNode == null || paramsNode.isNull()) {
            return List.of();
        }
        List<ExtractedParameter> params = new ArrayList<>();
        int count = paramsNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode p = paramsNode.getNamedChild(i);
            if ("formal_parameter".equals(p.getType())) {
                TSNode typeNode = p.getChildByFieldName("type");
                TSNode nameNode = p.getChildByFieldName("name");
                if (typeNode != null && !typeNode.isNull() && nameNode != null && !nameNode.isNull()) {
                    String type = normalizeWhitespace(sliceText(typeNode));
                    String name = sliceText(nameNode).trim();
                    if (!type.isEmpty() && !name.isEmpty()) {
                        ModifiersAndAnnotations modAnn = extractModifiersAndAnnotations(p);
                        params.add(new ExtractedParameter(name, type, false, modAnn.annotations()));
                    }
                }
            } else if ("spread_parameter".equals(p.getType())) {
                ExtractedParameter vararg = extractSpreadParameter(p);
                if (vararg != null) {
                    params.add(vararg);
                }
            }
        }
        return params;
    }

    private ExtractedParameter extractSpreadParameter(TSNode spreadNode) {
        String declaredType = null;
        String name = null;
        ModifiersAndAnnotations modAnn = extractModifiersAndAnnotations(spreadNode);
        int count = spreadNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode ch = spreadNode.getNamedChild(i);
            String type = ch.getType();
            if ("modifiers".equals(type)) {
                continue;
            }
            if ("variable_declarator".equals(type)) {
                TSNode n = ch.getChildByFieldName("name");
                if (n != null && !n.isNull()) {
                    name = sliceText(n).trim();
                }
            } else if (declaredType == null) {
                declaredType = normalizeWhitespace(sliceText(ch)) + "...";
            }
        }
        if (declaredType == null || name == null || name.isEmpty()) {
            return null;
        }
        return new ExtractedParameter(name, declaredType, true, modAnn.annotations());
    }

    private List<String> extractThrows(TSNode methodNode) {
        List<String> throwsTypes = new ArrayList<>();
        int count = methodNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode ch = methodNode.getNamedChild(i);
            if ("throws".equals(ch.getType())) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    String text = normalizeWhitespace(sliceText(ch.getNamedChild(j)));
                    if (!text.isEmpty()) {
                        throwsTypes.add(text);
                    }
                }
            }
        }
        return throwsTypes;
    }

    private List<String> extractTypeParameters(TSNode node) {
        TSNode tpNode = node.getChildByFieldName("type_parameters");
        if (tpNode == null || tpNode.isNull()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (int i = 0; i < tpNode.getNamedChildCount(); i++) {
            TSNode ch = tpNode.getNamedChild(i);
            if ("type_parameter".equals(ch.getType())) {
                String text = normalizeWhitespace(sliceText(ch));
                if (!text.isEmpty()) {
                    result.add(text);
                }
            }
        }
        return result;
    }

    private List<String> extractExtends(TSNode typeNode) {
        List<String> result = new ArrayList<>();
        TSNode superclass = typeNode.getChildByFieldName("superclass");
        if (superclass != null && !superclass.isNull()) {
            for (int i = 0; i < superclass.getNamedChildCount(); i++) {
                String text = normalizeWhitespace(sliceText(superclass.getNamedChild(i)));
                if (!text.isEmpty()) {
                    result.add(text);
                }
            }
        }
        for (int i = 0; i < typeNode.getNamedChildCount(); i++) {
            TSNode ch = typeNode.getNamedChild(i);
            if ("extends_interfaces".equals(ch.getType())) {
                collectTypeList(ch, result);
            }
        }
        return result;
    }

    private List<String> extractImplements(TSNode typeNode) {
        List<String> result = new ArrayList<>();
        TSNode interfaces = typeNode.getChildByFieldName("interfaces");
        if (interfaces != null && !interfaces.isNull()) {
            collectTypeList(interfaces, result);
        }
        return result;
    }

    private void collectTypeList(TSNode container, List<String> out) {
        for (int i = 0; i < container.getNamedChildCount(); i++) {
            TSNode ch = container.getNamedChild(i);
            if ("type_list".equals(ch.getType())) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    String text = normalizeWhitespace(sliceText(ch.getNamedChild(j)));
                    if (!text.isEmpty()) {
                        out.add(text);
                    }
                }
            }
        }
    }

    private ModifiersAndAnnotations extractModifiersAndAnnotations(TSNode parent) {
        List<String> modifiers = new ArrayList<>();
        List<String> annotations = new ArrayList<>();
        for (int i = 0; i < parent.getNamedChildCount(); i++) {
            TSNode ch = parent.getNamedChild(i);
            if ("modifiers".equals(ch.getType())) {
                int total = ch.getChildCount();
                for (int j = 0; j < total; j++) {
                    TSNode item = ch.getChild(j);
                    if (ANNOTATION_NODES.contains(item.getType())) {
                        String ann = normalizeWhitespace(sliceText(item));
                        if (!ann.isEmpty()) {
                            annotations.add(ann);
                        }
                    } else if (!item.isNamed()) {
                        String mod = sliceText(item).trim();
                        if (!mod.isEmpty()) {
                            modifiers.add(mod);
                        }
                    }
                }
            }
        }
        return new ModifiersAndAnnotations(modifiers, annotations);
    }

    private static TSNode findTypeBody(TSNode typeNode) {
        TSNode body = typeNode.getChildByFieldName("body");
        if (body != null && !body.isNull()) {
            return body;
        }
        return null;
    }

    static JavaDeclarationKind mapTypeKind(String nodeType) {
        return switch (nodeType) {
            case "class_declaration" -> JavaDeclarationKind.CLASS;
            case "interface_declaration" -> JavaDeclarationKind.INTERFACE;
            case "enum_declaration" -> JavaDeclarationKind.ENUM;
            case "record_declaration" -> JavaDeclarationKind.RECORD;
            case "annotation_type_declaration" -> JavaDeclarationKind.ANNOTATION;
            default -> throw new IllegalArgumentException("Unsupported type node: " + nodeType);
        };
    }

    SourceSpan toSpan(TSNode node) {
        var startPoint = node.getStartPoint();
        var endPoint = node.getEndPoint();
        int startLine = startPoint.getRow() + 1;
        int endLine = Math.max(startLine, endPoint.getRow() + 1);
        int startCol = Math.max(0, startPoint.getColumn());
        int endCol = Math.max(0, endPoint.getColumn());
        int startByte = Math.max(0, node.getStartByte() + bomOffset);
        int endByte = Math.min(originalLength, Math.max(startByte, node.getEndByte() + bomOffset));
        return new SourceSpan(startLine, endLine, startCol, endCol, startByte, endByte);
    }

    String sliceText(TSNode node) {
        int start = Math.max(0, node.getStartByte());
        int end = Math.min(parseBytes.length, node.getEndByte());
        if (end <= start) {
            return "";
        }
        return new String(parseBytes, start, end - start, StandardCharsets.UTF_8);
    }

    static String normalizeWhitespace(String text) {
        return text.trim().replaceAll("\\s+", " ");
    }

    private void incrementDeclarations() {
        declarationCount++;
        if (declarationCount > maxDeclarationsPerFile) {
            throw new ExtractionLimitException(
                    BatchFileOutcome.SKIPPED_DECLARATION_LIMIT,
                    "MAX_DECLARATIONS",
                    "Exceeded maxDeclarationsPerFile=" + maxDeclarationsPerFile);
        }
    }

    void checkBudget() {
        if (cancellationToken.isCancelled()) {
            throw new ExtractionLimitException(
                    BatchFileOutcome.CANCELLED,
                    "CANCELLED",
                    "Cancelled during AST traversal");
        }
        if (System.nanoTime() > deadlineNanos) {
            throw new ExtractionLimitException(
                    BatchFileOutcome.TIMED_OUT,
                    "TRAVERSAL_TIMEOUT",
                    "Exceeded per-file traversal deadline");
        }
    }

    private record ModifiersAndAnnotations(List<String> modifiers, List<String> annotations) {
    }
}
