package dev.quill.engine.indexer.ast.treesitter;

import dev.quill.engine.indexer.ast.BatchFileOutcome;
import dev.quill.engine.indexer.ast.ExtractedField;
import dev.quill.engine.indexer.ast.ExtractedMethod;
import dev.quill.engine.indexer.ast.ExtractedParameter;
import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.ParseProvenance;
import dev.quill.engine.indexer.ast.SourceSpan;
import dev.quill.engine.indexer.ast.reference.AttributionStatus;
import dev.quill.engine.indexer.ast.reference.ImportDirective;
import dev.quill.engine.indexer.ast.reference.ReferenceCandidate;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaVisitor.ExtractionLimitException;
import dev.quill.engine.indexer.symbol.JavaSymbolIdentityGenerator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.treesitter.TSNode;

/**
 * Traverses a Tree-sitter Java CST in deterministic source order to extract
 * package, import directives, and syntactic reference candidates without retaining native nodes.
 */
final class TreeSitterJavaReferenceVisitor {

    private final String filePath;
    private final TreeSitterJavaVisitor support;
    private final int maxTraversalDepth;
    private final ParseProvenance provenance;

    private final List<ImportDirective> imports = new ArrayList<>();
    private final List<ReferenceCandidate> candidates = new ArrayList<>();

    TreeSitterJavaReferenceVisitor(
            String filePath,
            TreeSitterJavaVisitor support,
            int maxTraversalDepth,
            ParseProvenance provenance) {
        this.filePath = filePath;
        this.support = support;
        this.maxTraversalDepth = maxTraversalDepth;
        this.provenance = provenance;
    }

    ExtractionResult extract(TSNode root, String packageName) {
        int count = root.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            support.checkBudget();
            TSNode child = root.getNamedChild(i);
            String type = child.getType();
            if ("import_declaration".equals(type)) {
                extractImport(child);
            } else if (TreeSitterJavaVisitor.TYPE_NODES.contains(type)) {
                visitTypeDeclaration(child, packageName, null, Set.of(), 1);
            }
        }
        return new ExtractionResult(imports, candidates);
    }

    private void extractImport(TSNode node) {
        boolean isStatic = false;
        int totalChildren = node.getChildCount();
        for (int i = 0; i < totalChildren; i++) {
            TSNode ch = node.getChild(i);
            if (!ch.isNamed() && "static".equals(support.sliceText(ch))) {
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
                baseTarget = support.sliceText(ch).trim();
            } else if ("asterisk".equals(type)) {
                isWildcard = true;
            }
        }
        if (baseTarget == null || baseTarget.isBlank()) {
            return;
        }

        String target = isWildcard ? baseTarget + ".*" : baseTarget;
        SourceSpan span = support.toSpan(node);
        String declText = TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(node));
        imports.add(new ImportDirective(target, isStatic, isWildcard, span, declText));

        String context = isStatic
                ? (isWildcard ? "STATIC_WILDCARD_IMPORT" : "STATIC_IMPORT")
                : (isWildcard ? "WILDCARD_IMPORT" : "EXPLICIT_IMPORT");
        candidates.add(new ReferenceCandidate(
                filePath,
                null,
                AttributionStatus.FILE_LEVEL,
                ReferenceKind.IMPORT,
                target,
                null,
                null,
                span,
                context,
                provenance));
    }

    private void visitTypeDeclaration(
            TSNode typeNode,
            String packageName,
            String parentQualifiedName,
            Set<String> outerTypeParams,
            int depth) {
        checkDepth(depth);
        support.checkBudget();

        TSNode nameNode = typeNode.getChildByFieldName("name");
        OwnerScope typeScope;
        String qualifiedName = null;
        if (nameNode == null || nameNode.isNull() || nameNode.isMissing()) {
            typeScope = new OwnerScope(null, AttributionStatus.UNATTRIBUTED_SYNTAX_ERROR);
        } else {
            String simpleName = support.sliceText(nameNode).trim();
            if (simpleName.isEmpty()) {
                typeScope = new OwnerScope(null, AttributionStatus.UNATTRIBUTED_SYNTAX_ERROR);
            } else {
                JavaDeclarationKind kind = TreeSitterJavaVisitor.mapTypeKind(typeNode.getType());
                qualifiedName = parentQualifiedName != null
                        ? parentQualifiedName + "." + simpleName
                        : (packageName != null ? packageName + "." + simpleName : simpleName);
                String key = "java:v1:" + kind.name() + ":" + qualifiedName;
                typeScope = new OwnerScope(key, AttributionStatus.ATTRIBUTED);
            }
        }

        Set<String> typeParamsInScope = new HashSet<>(outerTypeParams);
        collectTypeParameterNames(typeNode, typeParamsInScope);

        visitModifiersAnnotations(typeNode, typeScope, typeParamsInScope, depth + 1);
        visitTypeParameterBounds(typeNode, typeScope, typeParamsInScope, depth + 1);
        visitSuperclass(typeNode, typeScope, typeParamsInScope, depth + 1);
        visitExtendsInterfaces(typeNode, typeScope, typeParamsInScope, depth + 1);
        visitImplementsInterfaces(typeNode, typeScope, typeParamsInScope, depth + 1);

        if ("record_declaration".equals(typeNode.getType())) {
            TSNode params = typeNode.getChildByFieldName("parameters");
            if (params != null && !params.isNull()) {
                visitFormalParameters(params, typeScope, typeParamsInScope, "RECORD_COMPONENT", depth + 1);
            }
        }

        TSNode bodyNode = typeNode.getChildByFieldName("body");
        if (bodyNode != null && !bodyNode.isNull()) {
            visitTypeBody(bodyNode, packageName, qualifiedName, typeScope, typeParamsInScope, depth + 1);
        }
    }

    private void visitTypeBody(
            TSNode bodyNode,
            String packageName,
            String ownerQualifiedName,
            OwnerScope typeScope,
            Set<String> typeParamsInScope,
            int depth) {
        checkDepth(depth);
        int count = bodyNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            support.checkBudget();
            TSNode member = bodyNode.getNamedChild(i);
            String type = member.getType();
            if ("enum_body_declarations".equals(type)) {
                visitTypeBody(member, packageName, ownerQualifiedName, typeScope, typeParamsInScope, depth + 1);
            } else if ("enum_constant".equals(type)) {
                visitEnumConstant(member, typeScope, typeParamsInScope, depth + 1);
            } else if ("field_declaration".equals(type)) {
                visitFieldDeclaration(member, ownerQualifiedName, typeScope, typeParamsInScope, depth + 1);
            } else if ("method_declaration".equals(type)) {
                visitMethodOrConstructor(member, false, ownerQualifiedName, typeScope, typeParamsInScope, depth + 1);
            } else if ("constructor_declaration".equals(type) || "compact_constructor_declaration".equals(type)) {
                visitMethodOrConstructor(member, true, ownerQualifiedName, typeScope, typeParamsInScope, depth + 1);
            } else if ("annotation_type_element_declaration".equals(type)) {
                visitAnnotationElement(member, ownerQualifiedName, typeScope, typeParamsInScope, depth + 1);
            } else if ("static_initializer".equals(type) || "block".equals(type)) {
                OwnerScope initScope = new OwnerScope(null, AttributionStatus.UNATTRIBUTED_INITIALIZER);
                visitExpressionOrStatementChildren(member, initScope, typeParamsInScope, depth + 1);
            } else if (TreeSitterJavaVisitor.TYPE_NODES.contains(type)) {
                visitTypeDeclaration(member, packageName, ownerQualifiedName, typeParamsInScope, depth + 1);
            }
        }
    }

    private void visitEnumConstant(
            TSNode enumConst, OwnerScope typeScope, Set<String> typeParamsInScope, int depth) {
        visitModifiersAnnotations(enumConst, typeScope, typeParamsInScope, depth + 1);
        TSNode args = enumConst.getChildByFieldName("arguments");
        if (args != null && !args.isNull()) {
            visitExpressionOrStatementChildren(args, typeScope, typeParamsInScope, depth + 1);
        }
        TSNode body = enumConst.getChildByFieldName("body");
        if (body != null && !body.isNull()) {
            visitExpressionOrStatementChildren(body, typeScope, typeParamsInScope, depth + 1);
        }
    }

    private void visitFieldDeclaration(
            TSNode fieldNode,
            String ownerQualifiedName,
            OwnerScope fallbackScope,
            Set<String> typeParamsInScope,
            int depth) {
        TSNode typeNode = fieldNode.getChildByFieldName("type");
        String declaredType = (typeNode != null && !typeNode.isNull())
                ? TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(typeNode))
                : "";

        List<OwnerScope> declaratorScopes = new ArrayList<>();
        List<TSNode> declarators = new ArrayList<>();
        int count = fieldNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode ch = fieldNode.getNamedChild(i);
            if ("variable_declarator".equals(ch.getType())) {
                declarators.add(ch);
                TSNode nameNode = ch.getChildByFieldName("name");
                OwnerScope scope = fallbackScope;
                if (ownerQualifiedName != null && !declaredType.isEmpty()
                        && nameNode != null && !nameNode.isNull() && !nameNode.isMissing()) {
                    String fieldName = support.sliceText(nameNode).trim();
                    if (!fieldName.isEmpty()) {
                        var fieldModel = new ExtractedField(
                                fieldName, declaredType, List.of(), List.of(), support.toSpan(fieldNode));
                        String key = JavaSymbolIdentityGenerator.fieldKey(ownerQualifiedName, fieldModel);
                        scope = new OwnerScope(key, AttributionStatus.ATTRIBUTED);
                    }
                }
                declaratorScopes.add(scope);
            }
        }

        OwnerScope declarationScope = declaratorScopes.isEmpty() ? fallbackScope : declaratorScopes.get(0);
        visitModifiersAnnotations(fieldNode, declarationScope, typeParamsInScope, depth + 1);
        if (typeNode != null && !typeNode.isNull()) {
            visitTypeNode(typeNode, declarationScope, typeParamsInScope, "FIELD_TYPE", depth + 1);
        }

        for (int i = 0; i < declarators.size(); i++) {
            TSNode decl = declarators.get(i);
            OwnerScope declScope = declaratorScopes.get(i);
            TSNode value = decl.getChildByFieldName("value");
            if (value != null && !value.isNull()) {
                visitExpressionOrStatement(value, declScope, typeParamsInScope, depth + 1);
            }
        }
    }

    private void visitMethodOrConstructor(
            TSNode methodNode,
            boolean constructor,
            String ownerQualifiedName,
            OwnerScope fallbackScope,
            Set<String> outerTypeParams,
            int depth) {
        OwnerScope methodScope = computeMethodScope(methodNode, constructor, ownerQualifiedName, fallbackScope);

        Set<String> methodTypeParams = new HashSet<>(outerTypeParams);
        collectTypeParameterNames(methodNode, methodTypeParams);

        visitModifiersAnnotations(methodNode, methodScope, methodTypeParams, depth + 1);
        visitTypeParameterBounds(methodNode, methodScope, methodTypeParams, depth + 1);

        if (!constructor) {
            TSNode returnTypeNode = methodNode.getChildByFieldName("type");
            if (returnTypeNode != null && !returnTypeNode.isNull()) {
                visitTypeNode(returnTypeNode, methodScope, methodTypeParams, "RETURN_TYPE", depth + 1);
            }
        }

        TSNode paramsNode = methodNode.getChildByFieldName("parameters");
        if (paramsNode != null && !paramsNode.isNull()) {
            visitFormalParameters(paramsNode, methodScope, methodTypeParams, "PARAM_TYPE", depth + 1);
        }

        visitThrowsClause(methodNode, methodScope, methodTypeParams, depth + 1);

        TSNode bodyNode = methodNode.getChildByFieldName("body");
        if (bodyNode != null && !bodyNode.isNull()) {
            visitExpressionOrStatementChildren(bodyNode, methodScope, methodTypeParams, depth + 1);
        }
    }

    private void visitAnnotationElement(
            TSNode elemNode,
            String ownerQualifiedName,
            OwnerScope fallbackScope,
            Set<String> typeParamsInScope,
            int depth) {
        TSNode nameNode = elemNode.getChildByFieldName("name");
        TSNode typeNode = elemNode.getChildByFieldName("type");
        OwnerScope elemScope = fallbackScope;
        if (ownerQualifiedName != null && nameNode != null && !nameNode.isNull()
                && typeNode != null && !typeNode.isNull()) {
            String name = support.sliceText(nameNode).trim();
            String returnType = TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(typeNode));
            if (!name.isEmpty() && !returnType.isEmpty()) {
                var methodModel = new ExtractedMethod(
                        name, false, returnType, List.of(), List.of(), List.of(),
                        List.of(), List.of(), support.toSpan(elemNode));
                String key = JavaSymbolIdentityGenerator.methodKey(ownerQualifiedName, methodModel);
                elemScope = new OwnerScope(key, AttributionStatus.ATTRIBUTED);
            }
        }
        visitModifiersAnnotations(elemNode, elemScope, typeParamsInScope, depth + 1);
        if (typeNode != null && !typeNode.isNull()) {
            visitTypeNode(typeNode, elemScope, typeParamsInScope, "RETURN_TYPE", depth + 1);
        }
        TSNode defaultVal = elemNode.getChildByFieldName("value");
        if (defaultVal != null && !defaultVal.isNull()) {
            visitExpressionOrStatement(defaultVal, elemScope, typeParamsInScope, depth + 1);
        }
    }

    private OwnerScope computeMethodScope(
            TSNode methodNode,
            boolean constructor,
            String ownerQualifiedName,
            OwnerScope fallbackScope) {
        if (ownerQualifiedName == null) {
            return new OwnerScope(null, AttributionStatus.UNATTRIBUTED_SYNTAX_ERROR);
        }
        TSNode nameNode = methodNode.getChildByFieldName("name");
        if (nameNode == null || nameNode.isNull() || nameNode.isMissing()) {
            return new OwnerScope(null, AttributionStatus.UNATTRIBUTED_SYNTAX_ERROR);
        }
        String name = support.sliceText(nameNode).trim();
        if (name.isEmpty()) {
            return new OwnerScope(null, AttributionStatus.UNATTRIBUTED_SYNTAX_ERROR);
        }
        String returnType = null;
        if (!constructor) {
            TSNode typeNode = methodNode.getChildByFieldName("type");
            if (typeNode == null || typeNode.isNull() || typeNode.isMissing()) {
                return new OwnerScope(null, AttributionStatus.UNATTRIBUTED_SYNTAX_ERROR);
            }
            returnType = TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(typeNode));
            if (returnType.isEmpty()) {
                return new OwnerScope(null, AttributionStatus.UNATTRIBUTED_SYNTAX_ERROR);
            }
        }
        List<ExtractedParameter> params = support.extractParameters(methodNode.getChildByFieldName("parameters"));
        var methodModel = new ExtractedMethod(
                name, constructor, returnType, List.of(), params, List.of(),
                List.of(), List.of(), support.toSpan(methodNode));
        return new OwnerScope(
                JavaSymbolIdentityGenerator.methodKey(ownerQualifiedName, methodModel),
                AttributionStatus.ATTRIBUTED);
    }

    private void collectTypeParameterNames(TSNode node, Set<String> out) {
        TSNode tpNode = node.getChildByFieldName("type_parameters");
        if (tpNode == null || tpNode.isNull()) {
            return;
        }
        for (int i = 0; i < tpNode.getNamedChildCount(); i++) {
            TSNode ch = tpNode.getNamedChild(i);
            if ("type_parameter".equals(ch.getType())) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    TSNode id = ch.getNamedChild(j);
                    if ("type_identifier".equals(id.getType())) {
                        String name = support.sliceText(id).trim();
                        if (!name.isEmpty()) {
                            out.add(name);
                        }
                        break;
                    }
                }
            }
        }
    }

    private void visitTypeParameterBounds(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode tpNode = node.getChildByFieldName("type_parameters");
        if (tpNode == null || tpNode.isNull()) {
            return;
        }
        for (int i = 0; i < tpNode.getNamedChildCount(); i++) {
            TSNode tp = tpNode.getNamedChild(i);
            if ("type_parameter".equals(tp.getType())) {
                for (int j = 0; j < tp.getNamedChildCount(); j++) {
                    TSNode ch = tp.getNamedChild(j);
                    if ("type_bound".equals(ch.getType())) {
                        for (int k = 0; k < ch.getNamedChildCount(); k++) {
                            visitTypeNode(ch.getNamedChild(k), scope, typeParamsInScope, "GENERIC_BOUND", depth + 1);
                        }
                    } else if (TreeSitterJavaVisitor.ANNOTATION_NODES.contains(ch.getType())) {
                        visitAnnotation(ch, scope, typeParamsInScope, depth + 1);
                    }
                }
            }
        }
    }

    private void visitSuperclass(TSNode typeNode, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode superclass = typeNode.getChildByFieldName("superclass");
        if (superclass == null || superclass.isNull()) {
            return;
        }
        for (int i = 0; i < superclass.getNamedChildCount(); i++) {
            visitSuperOrInterfaceType(
                    superclass.getNamedChild(i), ReferenceKind.EXTENDS, "CLASS_EXTENDS",
                    scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitExtendsInterfaces(TSNode typeNode, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        for (int i = 0; i < typeNode.getNamedChildCount(); i++) {
            TSNode ch = typeNode.getNamedChild(i);
            if ("extends_interfaces".equals(ch.getType())) {
                visitTypeListAsKind(ch, ReferenceKind.EXTENDS, "INTERFACE_EXTENDS",
                        scope, typeParamsInScope, depth + 1);
            }
        }
    }

    private void visitImplementsInterfaces(
            TSNode typeNode, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode interfaces = typeNode.getChildByFieldName("interfaces");
        if (interfaces != null && !interfaces.isNull()) {
            visitTypeListAsKind(interfaces, ReferenceKind.IMPLEMENTS, "IMPLEMENTS",
                    scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitTypeListAsKind(
            TSNode container,
            ReferenceKind kind,
            String syntacticContext,
            OwnerScope scope,
            Set<String> typeParamsInScope,
            int depth) {
        for (int i = 0; i < container.getNamedChildCount(); i++) {
            TSNode ch = container.getNamedChild(i);
            if ("type_list".equals(ch.getType())) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    visitSuperOrInterfaceType(
                            ch.getNamedChild(j), kind, syntacticContext, scope, typeParamsInScope, depth + 1);
                }
            }
        }
    }

    private void visitSuperOrInterfaceType(
            TSNode typeNode,
            ReferenceKind kind,
            String syntacticContext,
            OwnerScope scope,
            Set<String> typeParamsInScope,
            int depth) {
        checkDepth(depth);
        String nodeType = typeNode.getType();
        if ("generic_type".equals(nodeType)) {
            TSNode baseType = findGenericBaseType(typeNode);
            if (baseType != null) {
                emitTypeCandidate(baseType, kind, syntacticContext, scope, typeParamsInScope);
            }
            visitTypeArgumentsOf(typeNode, scope, typeParamsInScope, depth + 1);
            return;
        }
        emitTypeCandidate(typeNode, kind, syntacticContext, scope, typeParamsInScope);
        visitScopedTypeArguments(typeNode, scope, typeParamsInScope, depth + 1);
    }

    private void visitThrowsClause(TSNode methodNode, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        for (int i = 0; i < methodNode.getNamedChildCount(); i++) {
            TSNode ch = methodNode.getNamedChild(i);
            if ("throws".equals(ch.getType())) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    TSNode exType = ch.getNamedChild(j);
                    emitTypeCandidate(exType, ReferenceKind.THROWS, "THROWS", scope, typeParamsInScope);
                }
            }
        }
    }

    private void visitFormalParameters(
            TSNode paramsNode,
            OwnerScope scope,
            Set<String> typeParamsInScope,
            String paramContext,
            int depth) {
        for (int i = 0; i < paramsNode.getNamedChildCount(); i++) {
            TSNode p = paramsNode.getNamedChild(i);
            String pType = p.getType();
            if ("formal_parameter".equals(pType)) {
                visitModifiersAnnotations(p, scope, typeParamsInScope, depth + 1);
                TSNode typeNode = p.getChildByFieldName("type");
                if (typeNode != null && !typeNode.isNull()) {
                    visitTypeNode(typeNode, scope, typeParamsInScope, paramContext, depth + 1);
                }
            } else if ("spread_parameter".equals(pType)) {
                visitModifiersAnnotations(p, scope, typeParamsInScope, depth + 1);
                for (int j = 0; j < p.getNamedChildCount(); j++) {
                    TSNode ch = p.getNamedChild(j);
                    if (!"modifiers".equals(ch.getType()) && !"variable_declarator".equals(ch.getType())) {
                        visitTypeNode(ch, scope, typeParamsInScope, paramContext, depth + 1);
                        break;
                    }
                }
            }
        }
    }

    private void visitModifiersAnnotations(
            TSNode parent, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        for (int i = 0; i < parent.getNamedChildCount(); i++) {
            TSNode ch = parent.getNamedChild(i);
            if ("modifiers".equals(ch.getType())) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    TSNode item = ch.getNamedChild(j);
                    if (TreeSitterJavaVisitor.ANNOTATION_NODES.contains(item.getType())) {
                        visitAnnotation(item, scope, typeParamsInScope, depth + 1);
                    }
                }
            }
        }
    }

    private void visitAnnotation(TSNode annNode, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        checkDepth(depth);
        support.checkBudget();
        TSNode nameNode = annNode.getChildByFieldName("name");
        if (nameNode != null && !nameNode.isNull() && !nameNode.isMissing()) {
            String name = TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(nameNode));
            if (!name.isEmpty()) {
                emitCandidate(scope, ReferenceKind.ANNOTATION, name, null, null,
                        support.toSpan(annNode), "ANNOTATION");
            }
        }
        TSNode args = annNode.getChildByFieldName("arguments");
        if (args != null && !args.isNull()) {
            visitExpressionOrStatementChildren(args, scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitTypeNode(
            TSNode typeNode,
            OwnerScope scope,
            Set<String> typeParamsInScope,
            String syntacticContext,
            int depth) {
        if (typeNode == null || typeNode.isNull()) {
            return;
        }
        checkDepth(depth);
        support.checkBudget();

        String nodeType = typeNode.getType();
        switch (nodeType) {
            case "integral_type", "floating_point_type", "boolean_type", "void_type" -> {
                return;
            }
            case "array_type" -> {
                TSNode elem = typeNode.getChildByFieldName("element");
                if (elem != null && !elem.isNull()) {
                    visitTypeNode(elem, scope, typeParamsInScope, "ARRAY_COMPONENT", depth + 1);
                }
                return;
            }
            case "generic_type" -> {
                TSNode baseType = findGenericBaseType(typeNode);
                if (baseType != null) {
                    visitTypeNode(baseType, scope, typeParamsInScope, syntacticContext, depth + 1);
                }
                visitTypeArgumentsOf(typeNode, scope, typeParamsInScope, depth + 1);
                return;
            }
            case "annotated_type" -> {
                for (int i = 0; i < typeNode.getNamedChildCount(); i++) {
                    TSNode ch = typeNode.getNamedChild(i);
                    if (TreeSitterJavaVisitor.ANNOTATION_NODES.contains(ch.getType())) {
                        visitAnnotation(ch, scope, typeParamsInScope, depth + 1);
                    } else {
                        visitTypeNode(ch, scope, typeParamsInScope, syntacticContext, depth + 1);
                    }
                }
                return;
            }
            case "wildcard" -> {
                for (int i = 0; i < typeNode.getNamedChildCount(); i++) {
                    visitTypeNode(typeNode.getNamedChild(i), scope, typeParamsInScope, "GENERIC_BOUND", depth + 1);
                }
                return;
            }
            case "type_identifier" -> {
                emitTypeCandidate(typeNode, ReferenceKind.TYPE_REF, syntacticContext, scope, typeParamsInScope);
                return;
            }
            case "scoped_type_identifier" -> {
                String cleanBase = extractScopedTypeBaseName(typeNode);
                if (!cleanBase.isEmpty()) {
                    emitCandidate(scope, ReferenceKind.TYPE_REF, cleanBase, null, null,
                            support.toSpan(typeNode), syntacticContext);
                }
                visitScopedTypeArguments(typeNode, scope, typeParamsInScope, depth + 1);
                return;
            }
            default -> {
                for (int i = 0; i < typeNode.getNamedChildCount(); i++) {
                    visitTypeNode(typeNode.getNamedChild(i), scope, typeParamsInScope, syntacticContext, depth + 1);
                }
            }
        }
    }

    private void visitTypeArgumentsOf(
            TSNode parent, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        for (int i = 0; i < parent.getNamedChildCount(); i++) {
            TSNode ch = parent.getNamedChild(i);
            if ("type_arguments".equals(ch.getType())) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    visitTypeNode(ch.getNamedChild(j), scope, typeParamsInScope, "GENERIC_ARG", depth + 1);
                }
            }
        }
    }

    private void visitScopedTypeArguments(
            TSNode scopedTypeNode, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        for (int i = 0; i < scopedTypeNode.getNamedChildCount(); i++) {
            TSNode ch = scopedTypeNode.getNamedChild(i);
            String t = ch.getType();
            if ("type_arguments".equals(t)) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    visitTypeNode(ch.getNamedChild(j), scope, typeParamsInScope, "GENERIC_ARG", depth + 1);
                }
            } else if ("generic_type".equals(t)) {
                visitTypeArgumentsOf(ch, scope, typeParamsInScope, depth + 1);
            } else if ("scoped_type_identifier".equals(t)) {
                visitScopedTypeArguments(ch, scope, typeParamsInScope, depth + 1);
            }
        }
    }

    private String extractScopedTypeBaseName(TSNode node) {
        StringBuilder sb = new StringBuilder();
        appendScopedTypeBaseName(node, sb);
        return sb.toString();
    }

    private void appendScopedTypeBaseName(TSNode node, StringBuilder sb) {
        String type = node.getType();
        if ("type_identifier".equals(type) || "identifier".equals(type) || "scoped_identifier".equals(type)) {
            if (!sb.isEmpty()) {
                sb.append('.');
            }
            sb.append(TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(node)));
            return;
        }
        if ("generic_type".equals(type)) {
            TSNode base = findGenericBaseType(node);
            if (base != null) {
                appendScopedTypeBaseName(base, sb);
            }
            return;
        }
        if ("scoped_type_identifier".equals(type)) {
            for (int i = 0; i < node.getNamedChildCount(); i++) {
                TSNode ch = node.getNamedChild(i);
                if (!"type_arguments".equals(ch.getType())) {
                    appendScopedTypeBaseName(ch, sb);
                }
            }
        }
    }

    private static TSNode findGenericBaseType(TSNode genericTypeNode) {
        for (int i = 0; i < genericTypeNode.getNamedChildCount(); i++) {
            TSNode ch = genericTypeNode.getNamedChild(i);
            if (!"type_arguments".equals(ch.getType())) {
                return ch;
            }
        }
        return null;
    }

    private void emitTypeCandidate(
            TSNode typeNode,
            ReferenceKind kind,
            String syntacticContext,
            OwnerScope scope,
            Set<String> typeParamsInScope) {
        String rawName = "scoped_type_identifier".equals(typeNode.getType())
                ? extractScopedTypeBaseName(typeNode)
                : TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(typeNode));
        if (rawName.isEmpty()) {
            return;
        }
        if (kind == ReferenceKind.TYPE_REF && typeParamsInScope.contains(rawName)) {
            return;
        }
        emitCandidate(scope, kind, rawName, null, null, support.toSpan(typeNode), syntacticContext);
    }

    private void visitExpressionOrStatementChildren(
            TSNode parent, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        checkDepth(depth);
        int count = parent.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            visitExpressionOrStatement(parent.getNamedChild(i), scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitExpressionOrStatement(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        if (node == null || node.isNull()) {
            return;
        }
        checkDepth(depth);
        support.checkBudget();

        String type = node.getType();
        switch (type) {
            case "method_invocation" -> visitMethodInvocation(node, scope, typeParamsInScope, depth);
            case "object_creation_expression" -> visitObjectCreation(node, scope, typeParamsInScope, depth);
            case "explicit_constructor_invocation" -> visitExplicitConstructorInvocation(
                    node, scope, typeParamsInScope, depth);
            case "method_reference" -> visitMethodReference(node, scope, typeParamsInScope, depth);
            case "field_access" -> visitFieldAccess(node, scope, typeParamsInScope, depth);
            case "class_literal" -> visitClassLiteral(node, scope, typeParamsInScope, depth);
            case "local_variable_declaration" -> visitLocalVarOrTypedDecl(
                    node, scope, typeParamsInScope, "LOCAL_VAR_TYPE", depth);
            case "enhanced_for_statement" -> visitEnhancedFor(node, scope, typeParamsInScope, depth);
            case "catch_formal_parameter" -> visitCatchParam(node, scope, typeParamsInScope, depth);
            case "cast_expression" -> visitCastExpression(node, scope, typeParamsInScope, depth);
            case "instanceof_expression" -> visitInstanceofExpression(node, scope, typeParamsInScope, depth);
            case "array_creation_expression" -> visitArrayCreation(node, scope, typeParamsInScope, depth);
            case "marker_annotation", "annotation" -> visitAnnotation(node, scope, typeParamsInScope, depth);
            default -> visitExpressionOrStatementChildren(node, scope, typeParamsInScope, depth);
        }
    }

    private void visitMethodInvocation(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode nameNode = node.getChildByFieldName("name");
        TSNode objectNode = node.getChildByFieldName("object");
        TSNode argsNode = node.getChildByFieldName("arguments");
        TSNode typeArgsNode = node.getChildByFieldName("type_arguments");

        if (nameNode != null && !nameNode.isNull()) {
            String methodName = support.sliceText(nameNode).trim();
            if (!methodName.isEmpty()) {
                String qualifier = (objectNode != null && !objectNode.isNull())
                        ? TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(objectNode))
                        : null;
                Integer arity = countArguments(argsNode);
                emitCandidate(scope, ReferenceKind.CALL, methodName, qualifier, arity,
                        support.toSpan(node), "METHOD_INVOCATION");
            }
        }

        if (objectNode != null && !objectNode.isNull()) {
            visitExpressionOrStatement(objectNode, scope, typeParamsInScope, depth + 1);
        }
        if (typeArgsNode != null && !typeArgsNode.isNull()) {
            for (int i = 0; i < typeArgsNode.getNamedChildCount(); i++) {
                visitTypeNode(typeArgsNode.getNamedChild(i), scope, typeParamsInScope, "GENERIC_ARG", depth + 1);
            }
        }
        if (argsNode != null && !argsNode.isNull()) {
            visitExpressionOrStatementChildren(argsNode, scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitObjectCreation(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode typeNode = node.getChildByFieldName("type");
        TSNode argsNode = node.getChildByFieldName("arguments");
        TSNode typeArgsNode = node.getChildByFieldName("type_arguments");

        String qualifier = null;
        if (typeNode != null && !typeNode.isNull()) {
            int typeStart = typeNode.getStartByte();
            for (int i = 0; i < node.getNamedChildCount(); i++) {
                TSNode ch = node.getNamedChild(i);
                if (ch.getEndByte() <= typeStart && !"type_arguments".equals(ch.getType())) {
                    qualifier = TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(ch));
                    visitExpressionOrStatement(ch, scope, typeParamsInScope, depth + 1);
                    break;
                }
            }
            String targetName = extractConstructorTypeName(typeNode);
            if (!targetName.isEmpty()) {
                emitCandidate(scope, ReferenceKind.CONSTRUCTOR_CALL, targetName, qualifier,
                        countArguments(argsNode), support.toSpan(node), "OBJECT_CREATION");
            }
            if ("generic_type".equals(typeNode.getType())) {
                visitTypeArgumentsOf(typeNode, scope, typeParamsInScope, depth + 1);
            } else if ("scoped_type_identifier".equals(typeNode.getType())) {
                visitScopedTypeArguments(typeNode, scope, typeParamsInScope, depth + 1);
            }
        }
        if (typeArgsNode != null && !typeArgsNode.isNull()) {
            for (int i = 0; i < typeArgsNode.getNamedChildCount(); i++) {
                visitTypeNode(typeArgsNode.getNamedChild(i), scope, typeParamsInScope, "GENERIC_ARG", depth + 1);
            }
        }
        if (argsNode != null && !argsNode.isNull()) {
            visitExpressionOrStatementChildren(argsNode, scope, typeParamsInScope, depth + 1);
        }
        for (int i = 0; i < node.getNamedChildCount(); i++) {
            TSNode ch = node.getNamedChild(i);
            if ("class_body".equals(ch.getType())) {
                visitExpressionOrStatementChildren(ch, scope, typeParamsInScope, depth + 1);
            }
        }
    }

    private String extractConstructorTypeName(TSNode typeNode) {
        String t = typeNode.getType();
        if ("generic_type".equals(t)) {
            TSNode base = findGenericBaseType(typeNode);
            return base != null ? extractConstructorTypeName(base) : "";
        }
        if ("scoped_type_identifier".equals(t)) {
            return extractScopedTypeBaseName(typeNode);
        }
        return TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(typeNode));
    }

    private void visitExplicitConstructorInvocation(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode ctorNode = node.getChildByFieldName("constructor");
        TSNode objectNode = node.getChildByFieldName("object");
        TSNode argsNode = node.getChildByFieldName("arguments");

        if (ctorNode != null && !ctorNode.isNull()) {
            String ctorName = support.sliceText(ctorNode).trim();
            String qualifier = (objectNode != null && !objectNode.isNull())
                    ? TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(objectNode))
                    : null;
            String context = "super".equals(ctorName) ? "SUPER_CONSTRUCTOR" : "THIS_CONSTRUCTOR";
            emitCandidate(scope, ReferenceKind.CONSTRUCTOR_CALL, ctorName, qualifier,
                    countArguments(argsNode), support.toSpan(node), context);
        }
        if (objectNode != null && !objectNode.isNull()) {
            visitExpressionOrStatement(objectNode, scope, typeParamsInScope, depth + 1);
        }
        if (argsNode != null && !argsNode.isNull()) {
            visitExpressionOrStatementChildren(argsNode, scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitMethodReference(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        boolean isConstructorRef = false;
        for (int i = 0; i < node.getChildCount(); i++) {
            TSNode ch = node.getChild(i);
            if (!ch.isNamed() && "new".equals(support.sliceText(ch))) {
                isConstructorRef = true;
                break;
            }
        }

        int namedCount = node.getNamedChildCount();
        TSNode receiver = namedCount > 0 ? node.getNamedChild(0) : null;
        String qualifier = (receiver != null && !receiver.isNull())
                ? TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(receiver))
                : null;

        if (isConstructorRef) {
            emitCandidate(scope, ReferenceKind.METHOD_REF, "new", qualifier, null,
                    support.toSpan(node), "CONSTRUCTOR_REF");
        } else if (namedCount >= 2) {
            TSNode member = node.getNamedChild(namedCount - 1);
            String memberName = support.sliceText(member).trim();
            if (!memberName.isEmpty()) {
                emitCandidate(scope, ReferenceKind.METHOD_REF, memberName, qualifier, null,
                        support.toSpan(node), "METHOD_REF");
            }
        }

        if (receiver != null && !receiver.isNull()) {
            String rType = receiver.getType();
            if ("field_access".equals(rType) || "method_invocation".equals(rType)
                    || "object_creation_expression".equals(rType)) {
                visitExpressionOrStatement(receiver, scope, typeParamsInScope, depth + 1);
            } else if ("generic_type".equals(rType)) {
                visitTypeArgumentsOf(receiver, scope, typeParamsInScope, depth + 1);
            }
        }
    }

    private void visitFieldAccess(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode objectNode = node.getChildByFieldName("object");
        TSNode fieldNode = node.getChildByFieldName("field");
        if (fieldNode != null && !fieldNode.isNull()) {
            String fieldName = support.sliceText(fieldNode).trim();
            if (!fieldName.isEmpty() && !"this".equals(fieldName) && !"class".equals(fieldName)) {
                String qualifier = (objectNode != null && !objectNode.isNull())
                        ? TreeSitterJavaVisitor.normalizeWhitespace(support.sliceText(objectNode))
                        : null;
                emitCandidate(scope, ReferenceKind.FIELD_ACCESS, fieldName, qualifier, null,
                        support.toSpan(node), "FIELD_ACCESS");
            }
        }
        if (objectNode != null && !objectNode.isNull()) {
            visitExpressionOrStatement(objectNode, scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitClassLiteral(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        if (node.getNamedChildCount() > 0) {
            visitTypeNode(node.getNamedChild(0), scope, typeParamsInScope, "CLASS_LITERAL", depth + 1);
        }
    }

    private void visitLocalVarOrTypedDecl(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, String context, int depth) {
        visitModifiersAnnotations(node, scope, typeParamsInScope, depth + 1);
        TSNode typeNode = node.getChildByFieldName("type");
        if (typeNode != null && !typeNode.isNull()) {
            visitTypeNode(typeNode, scope, typeParamsInScope, context, depth + 1);
        }
        for (int i = 0; i < node.getNamedChildCount(); i++) {
            TSNode ch = node.getNamedChild(i);
            if ("variable_declarator".equals(ch.getType())) {
                TSNode value = ch.getChildByFieldName("value");
                if (value != null && !value.isNull()) {
                    visitExpressionOrStatement(value, scope, typeParamsInScope, depth + 1);
                }
            }
        }
    }

    private void visitEnhancedFor(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode typeNode = node.getChildByFieldName("type");
        if (typeNode != null && !typeNode.isNull()) {
            visitTypeNode(typeNode, scope, typeParamsInScope, "LOCAL_VAR_TYPE", depth + 1);
        }
        TSNode value = node.getChildByFieldName("value");
        if (value != null && !value.isNull()) {
            visitExpressionOrStatement(value, scope, typeParamsInScope, depth + 1);
        }
        TSNode body = node.getChildByFieldName("body");
        if (body != null && !body.isNull()) {
            visitExpressionOrStatement(body, scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitCatchParam(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        for (int i = 0; i < node.getNamedChildCount(); i++) {
            TSNode ch = node.getNamedChild(i);
            if ("catch_type".equals(ch.getType())) {
                for (int j = 0; j < ch.getNamedChildCount(); j++) {
                    visitTypeNode(ch.getNamedChild(j), scope, typeParamsInScope, "CATCH_TYPE", depth + 1);
                }
            }
        }
    }

    private void visitCastExpression(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode typeNode = node.getChildByFieldName("type");
        if (typeNode != null && !typeNode.isNull()) {
            visitTypeNode(typeNode, scope, typeParamsInScope, "CAST_TYPE", depth + 1);
        }
        TSNode value = node.getChildByFieldName("value");
        if (value != null && !value.isNull()) {
            visitExpressionOrStatement(value, scope, typeParamsInScope, depth + 1);
        }
    }

    private void visitInstanceofExpression(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode left = node.getChildByFieldName("left");
        if (left != null && !left.isNull()) {
            visitExpressionOrStatement(left, scope, typeParamsInScope, depth + 1);
        }
        TSNode right = node.getChildByFieldName("right");
        if (right != null && !right.isNull()) {
            visitTypeNode(right, scope, typeParamsInScope, "INSTANCEOF_TYPE", depth + 1);
        }
    }

    private void visitArrayCreation(
            TSNode node, OwnerScope scope, Set<String> typeParamsInScope, int depth) {
        TSNode typeNode = node.getChildByFieldName("type");
        if (typeNode != null && !typeNode.isNull()) {
            visitTypeNode(typeNode, scope, typeParamsInScope, "ARRAY_COMPONENT", depth + 1);
        }
        for (int i = 0; i < node.getNamedChildCount(); i++) {
            TSNode ch = node.getNamedChild(i);
            String t = ch.getType();
            if ("dimensions_expr".equals(t) || "array_initializer".equals(t)) {
                visitExpressionOrStatement(ch, scope, typeParamsInScope, depth + 1);
            }
        }
    }

    private static Integer countArguments(TSNode argsNode) {
        if (argsNode == null || argsNode.isNull()) {
            return null;
        }
        int count = 0;
        int namedCount = argsNode.getNamedChildCount();
        for (int i = 0; i < namedCount; i++) {
            String t = argsNode.getNamedChild(i).getType();
            if (!"line_comment".equals(t) && !"block_comment".equals(t)) {
                count++;
            }
        }
        return count;
    }

    private void emitCandidate(
            OwnerScope scope,
            ReferenceKind kind,
            String targetName,
            String qualifierName,
            Integer arity,
            SourceSpan span,
            String syntacticContext) {
        candidates.add(new ReferenceCandidate(
                filePath,
                scope.symbolKey(),
                scope.status(),
                kind,
                targetName,
                qualifierName,
                arity,
                span,
                syntacticContext,
                provenance));
    }

    private void checkDepth(int depth) {
        if (depth > maxTraversalDepth) {
            throw new ExtractionLimitException(
                    BatchFileOutcome.SKIPPED_DEPTH_LIMIT,
                    "MAX_TRAVERSAL_DEPTH",
                    "Exceeded maxTraversalDepth=" + maxTraversalDepth);
        }
    }

    private record OwnerScope(String symbolKey, AttributionStatus status) {
    }

    record ExtractionResult(List<ImportDirective> imports, List<ReferenceCandidate> candidates) {
    }
}
