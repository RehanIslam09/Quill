package dev.quill.engine.graph.resolution;

import dev.quill.engine.graph.resolution.TypeResolver.TypeOutcome;
import dev.quill.engine.indexer.ast.reference.ReferenceCandidate;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Deterministic member resolver for method calls, constructor calls, field accesses, and method references.
 */
final class MemberResolver {

    private MemberResolver() {
    }

    static MemberOutcome resolveMethodCall(
            ReferenceCandidate candidate,
            ImportScope importScope,
            VersionSymbolIndex index) {
        if (candidate.arity() == null) {
            return MemberOutcome.unresolved("MISSING_ARITY");
        }
        int arity = candidate.arity();
        String methodName = candidate.candidateTargetName();
        String qualifier = candidate.qualifierName();
        Optional<SemanticSymbol> enclosingType = TypeResolver.findEnclosingType(
                candidate.enclosingSymbolKey(), index);

        // 1. Unqualified call: enclosing class + inheritance, then static imports
        if (qualifier == null || qualifier.isBlank()) {
            if (enclosingType.isPresent()) {
                MemberOutcome memberOutcome = findMethodInHierarchy(
                        enclosingType.get(), methodName, arity, true, importScope, index);
                if (memberOutcome != null) {
                    return memberOutcome;
                }
            }
            return resolveStaticImportedMethod(methodName, arity, importScope, index);
        }

        // 2. Explicit 'this' call
        if ("this".equals(qualifier)) {
            if (enclosingType.isEmpty()) {
                return MemberOutcome.unresolved("NO_ENCLOSING_TYPE");
            }
            MemberOutcome outcome = findMethodInHierarchy(
                    enclosingType.get(), methodName, arity, true, importScope, index);
            return outcome != null ? outcome : MemberOutcome.unresolved("METHOD_NOT_FOUND");
        }

        // 3. Explicit 'super' call
        if ("super".equals(qualifier)) {
            if (enclosingType.isEmpty()) {
                return MemberOutcome.unresolved("NO_ENCLOSING_TYPE");
            }
            MemberOutcome outcome = findMethodInHierarchy(
                    enclosingType.get(), methodName, arity, false, importScope, index);
            return outcome != null ? outcome : MemberOutcome.unresolved("SUPER_METHOD_NOT_FOUND");
        }

        // 4. Simple identifier receiver: check declared field on enclosing type, then static type name
        if (isSimpleIdentifier(qualifier)) {
            if (enclosingType.isPresent()) {
                Optional<SemanticSymbol> field = findFieldInHierarchy(
                        enclosingType.get(), qualifier, true, importScope, index);
                if (field.isPresent()) {
                    TypeOutcome fieldType = TypeResolver.resolveType(
                            field.get().returnType(), enclosingType.get().symbolKey(), importScope, index);
                    return resolveMethodOnTypeOutcome(
                            fieldType, methodName, arity, ResolutionMethod.RECEIVER_FIELD_TYPE_LOOKUP,
                            importScope, index);
                }
            }
            TypeOutcome staticType = TypeResolver.resolveType(
                    qualifier, candidate.enclosingSymbolKey(), importScope, index);
            if (staticType.status() != ResolutionStatus.UNRESOLVED) {
                return resolveMethodOnTypeOutcome(
                        staticType, methodName, arity, ResolutionMethod.MEMBER_LOOKUP, importScope, index);
            }
            return MemberOutcome.unresolved("UNKNOWN_RECEIVER_TYPE");
        }

        // 5. Qualified static type (e.g. com.example.Utils.helper()) or complex chained receiver
        if (isDottedIdentifier(qualifier)) {
            TypeOutcome staticType = TypeResolver.resolveType(
                    qualifier, candidate.enclosingSymbolKey(), importScope, index);
            if (staticType.status() != ResolutionStatus.UNRESOLVED) {
                return resolveMethodOnTypeOutcome(
                        staticType, methodName, arity, ResolutionMethod.MEMBER_LOOKUP, importScope, index);
            }
        }
        return MemberOutcome.unresolved("UNKNOWN_RECEIVER_TYPE");
    }

    static MemberOutcome resolveConstructorCall(
            ReferenceCandidate candidate,
            ImportScope importScope,
            VersionSymbolIndex index) {
        if (candidate.arity() == null) {
            return MemberOutcome.unresolved("MISSING_ARITY");
        }
        int arity = candidate.arity();
        String target = candidate.candidateTargetName();
        Optional<SemanticSymbol> enclosingType = TypeResolver.findEnclosingType(
                candidate.enclosingSymbolKey(), index);

        if ("this".equals(target)) {
            if (enclosingType.isEmpty()) {
                return MemberOutcome.unresolved("NO_ENCLOSING_TYPE");
            }
            return matchConstructorOnType(enclosingType.get(), arity);
        }

        if ("super".equals(target)) {
            if (enclosingType.isEmpty()) {
                return MemberOutcome.unresolved("NO_ENCLOSING_TYPE");
            }
            List<SemanticSymbol> parents = resolveSuperTypes(enclosingType.get(), importScope, index);
            if (parents.isEmpty()) {
                return MemberOutcome.unresolved("SUPER_TYPE_UNRESOLVED");
            }
            return matchConstructorOnType(parents.get(0), arity);
        }

        TypeOutcome typeOutcome = TypeResolver.resolveType(
                target, candidate.enclosingSymbolKey(), importScope, index);
        if (typeOutcome.status() == ResolutionStatus.EXTERNAL) {
            return MemberOutcome.external(typeOutcome.externalFqn(), typeOutcome.method());
        }
        if (typeOutcome.status() == ResolutionStatus.AMBIGUOUS) {
            return MemberOutcome.ambiguous(typeOutcome.candidateKeys(), typeOutcome.diagnosticCode());
        }
        if (typeOutcome.symbol() == null) {
            return MemberOutcome.unresolved(typeOutcome.diagnosticCode());
        }
        return matchConstructorOnType(typeOutcome.symbol(), arity);
    }

    static MemberOutcome resolveFieldAccess(
            ReferenceCandidate candidate,
            ImportScope importScope,
            VersionSymbolIndex index) {
        String fieldName = candidate.candidateTargetName();
        String qualifier = candidate.qualifierName();
        Optional<SemanticSymbol> enclosingType = TypeResolver.findEnclosingType(
                candidate.enclosingSymbolKey(), index);

        if (qualifier == null || qualifier.isBlank()) {
            return MemberOutcome.unresolved("MISSING_FIELD_QUALIFIER");
        }

        if ("this".equals(qualifier)) {
            if (enclosingType.isEmpty()) {
                return MemberOutcome.unresolved("NO_ENCLOSING_TYPE");
            }
            Optional<SemanticSymbol> field = findFieldInHierarchy(
                    enclosingType.get(), fieldName, true, importScope, index);
            if (field.isPresent()) {
                ResolutionMethod method = enclosingType.get().symbolKey().equals(field.get().parentSymbolKey())
                        ? ResolutionMethod.MEMBER_LOOKUP
                        : ResolutionMethod.INHERITANCE_LOOKUP;
                return MemberOutcome.resolved(field.get().symbolKey(), method);
            }
            return MemberOutcome.unresolved("FIELD_NOT_FOUND");
        }

        if ("super".equals(qualifier)) {
            if (enclosingType.isEmpty()) {
                return MemberOutcome.unresolved("NO_ENCLOSING_TYPE");
            }
            Optional<SemanticSymbol> field = findFieldInHierarchy(
                    enclosingType.get(), fieldName, false, importScope, index);
            return field.map(s -> MemberOutcome.resolved(s.symbolKey(), ResolutionMethod.INHERITANCE_LOOKUP))
                    .orElseGet(() -> MemberOutcome.unresolved("SUPER_FIELD_NOT_FOUND"));
        }

        if (isSimpleIdentifier(qualifier) && enclosingType.isPresent()) {
            Optional<SemanticSymbol> receiverField = findFieldInHierarchy(
                    enclosingType.get(), qualifier, true, importScope, index);
            if (receiverField.isPresent()) {
                TypeOutcome fieldType = TypeResolver.resolveType(
                        receiverField.get().returnType(), enclosingType.get().symbolKey(), importScope, index);
                return resolveFieldOnTypeOutcome(
                        fieldType, fieldName, ResolutionMethod.RECEIVER_FIELD_TYPE_LOOKUP, importScope, index);
            }
        }

        if (isDottedIdentifier(qualifier)) {
            TypeOutcome staticType = TypeResolver.resolveType(
                    qualifier, candidate.enclosingSymbolKey(), importScope, index);
            if (staticType.status() != ResolutionStatus.UNRESOLVED) {
                return resolveFieldOnTypeOutcome(
                        staticType, fieldName, ResolutionMethod.MEMBER_LOOKUP, importScope, index);
            }
        }
        return MemberOutcome.unresolved("UNKNOWN_RECEIVER_TYPE");
    }

    static MemberOutcome resolveMethodReference(
            ReferenceCandidate candidate,
            ImportScope importScope,
            VersionSymbolIndex index) {
        String qualifier = candidate.qualifierName();
        String target = candidate.candidateTargetName();
        if (qualifier == null || qualifier.isBlank()) {
            return MemberOutcome.unresolved("UNKNOWN_RECEIVER_TYPE");
        }
        if ("this".equals(qualifier) || "super".equals(qualifier)) {
            return MemberOutcome.unresolved("UNSUPPORTED_OR_UNRESOLVED_METHOD_REF");
        }
        if (isDottedIdentifier(qualifier)) {
            TypeOutcome typeOutcome = TypeResolver.resolveType(
                    qualifier, candidate.enclosingSymbolKey(), importScope, index);
            if (typeOutcome.status() == ResolutionStatus.EXTERNAL) {
                return MemberOutcome.external(typeOutcome.externalFqn() + "::" + target, typeOutcome.method());
            }
            if (typeOutcome.status() == ResolutionStatus.AMBIGUOUS) {
                return MemberOutcome.ambiguous(typeOutcome.candidateKeys(), typeOutcome.diagnosticCode());
            }
            if (typeOutcome.symbol() != null && "new".equals(target)) {
                return MemberOutcome.resolved(typeOutcome.symbol().symbolKey(), ResolutionMethod.CONSTRUCTOR_LOOKUP);
            }
        }
        return MemberOutcome.unresolved("METHOD_REF_OVERLOAD_OR_RECEIVER_UNRESOLVED");
    }

    private static MemberOutcome matchConstructorOnType(SemanticSymbol ownerType, int arity) {
        List<SemanticSymbol> matches = indexFindConstructors(ownerType, arity);
        if (matches.size() == 1) {
            return MemberOutcome.resolved(matches.get(0).symbolKey(), ResolutionMethod.CONSTRUCTOR_LOOKUP);
        }
        if (matches.size() > 1) {
            return MemberOutcome.ambiguous(
                    matches.stream().map(SemanticSymbol::symbolKey).sorted().toList(),
                    "SAME_ARITY_CONSTRUCTOR_OVERLOAD");
        }
        if (arity == 0 && !currentIndex().hasAnyExplicitConstructor(ownerType.symbolKey())) {
            return MemberOutcome.resolved(ownerType.symbolKey(), ResolutionMethod.CONSTRUCTOR_LOOKUP);
        }
        return MemberOutcome.unresolved("CONSTRUCTOR_NOT_FOUND");
    }

    private static final ThreadLocal<VersionSymbolIndex> INDEX_CTX = new ThreadLocal<>();

    private static List<SemanticSymbol> indexFindConstructors(SemanticSymbol ownerType, int arity) {
        return INDEX_CTX.get().findConstructors(ownerType.symbolKey(), arity);
    }

    private static VersionSymbolIndex currentIndex() {
        return INDEX_CTX.get();
    }

    static MemberOutcome withIndex(VersionSymbolIndex index, java.util.function.Supplier<MemberOutcome> action) {
        INDEX_CTX.set(index);
        try {
            return action.get();
        } finally {
            INDEX_CTX.remove();
        }
    }

    private static MemberOutcome resolveMethodOnTypeOutcome(
            TypeOutcome typeOutcome,
            String methodName,
            int arity,
            ResolutionMethod directMethod,
            ImportScope importScope,
            VersionSymbolIndex index) {
        if (typeOutcome.status() == ResolutionStatus.EXTERNAL) {
            return MemberOutcome.external(
                    typeOutcome.externalFqn() + "#" + methodName, typeOutcome.method());
        }
        if (typeOutcome.status() == ResolutionStatus.AMBIGUOUS) {
            return MemberOutcome.ambiguous(typeOutcome.candidateKeys(), typeOutcome.diagnosticCode());
        }
        if (typeOutcome.symbol() == null) {
            return MemberOutcome.unresolved(typeOutcome.diagnosticCode());
        }
        MemberOutcome found = findMethodInHierarchy(
                typeOutcome.symbol(), methodName, arity, true, importScope, index);
        if (found == null) {
            return MemberOutcome.unresolved("METHOD_NOT_FOUND");
        }
        if (found.status() == ResolutionStatus.RESOLVED && found.method() == ResolutionMethod.MEMBER_LOOKUP) {
            return MemberOutcome.resolved(found.targetSymbolKey(), directMethod);
        }
        return found;
    }

    private static MemberOutcome resolveFieldOnTypeOutcome(
            TypeOutcome typeOutcome,
            String fieldName,
            ResolutionMethod directMethod,
            ImportScope importScope,
            VersionSymbolIndex index) {
        if (typeOutcome.status() == ResolutionStatus.EXTERNAL) {
            return MemberOutcome.external(
                    typeOutcome.externalFqn() + "#" + fieldName, typeOutcome.method());
        }
        if (typeOutcome.status() == ResolutionStatus.AMBIGUOUS) {
            return MemberOutcome.ambiguous(typeOutcome.candidateKeys(), typeOutcome.diagnosticCode());
        }
        if (typeOutcome.symbol() == null) {
            return MemberOutcome.unresolved(typeOutcome.diagnosticCode());
        }
        Optional<SemanticSymbol> field = findFieldInHierarchy(
                typeOutcome.symbol(), fieldName, true, importScope, index);
        if (field.isPresent()) {
            ResolutionMethod method = typeOutcome.symbol().symbolKey().equals(field.get().parentSymbolKey())
                    ? directMethod
                    : ResolutionMethod.INHERITANCE_LOOKUP;
            return MemberOutcome.resolved(field.get().symbolKey(), method);
        }
        return MemberOutcome.unresolved("FIELD_NOT_FOUND");
    }

    private static MemberOutcome resolveStaticImportedMethod(
            String methodName,
            int arity,
            ImportScope importScope,
            VersionSymbolIndex index) {
        Set<String> candidateKeys = new LinkedHashSet<>();
        String externalMatch = null;
        for (String fullStatic : importScope.explicitStaticCandidates(methodName)) {
            int lastDot = fullStatic.lastIndexOf('.');
            if (lastDot <= 0) {
                continue;
            }
            String ownerFqn = fullStatic.substring(0, lastDot);
            Optional<SemanticSymbol> owner = index.findTypeByQualifiedName(ownerFqn);
            if (owner.isPresent()) {
                for (SemanticSymbol m : index.findMethods(owner.get().symbolKey(), methodName, arity)) {
                    candidateKeys.add(m.symbolKey());
                }
            } else if (TypeResolver.isExternalNamespace(ownerFqn, index) || !index.isEmpty()) {
                externalMatch = ownerFqn + "#" + methodName;
            }
        }
        for (String ownerFqn : importScope.wildcardStaticTypes()) {
            Optional<SemanticSymbol> owner = index.findTypeByQualifiedName(ownerFqn);
            if (owner.isPresent()) {
                for (SemanticSymbol m : index.findMethods(owner.get().symbolKey(), methodName, arity)) {
                    candidateKeys.add(m.symbolKey());
                }
            } else if (externalMatch == null && TypeResolver.isExternalNamespace(ownerFqn, index)) {
                externalMatch = ownerFqn + "#" + methodName;
            }
        }
        if (candidateKeys.size() == 1) {
            return MemberOutcome.resolved(candidateKeys.iterator().next(), ResolutionMethod.STATIC_IMPORT);
        }
        if (candidateKeys.size() > 1) {
            return MemberOutcome.ambiguous(
                    candidateKeys.stream().sorted().toList(), "AMBIGUOUS_STATIC_IMPORT");
        }
        if (externalMatch != null) {
            return MemberOutcome.external(externalMatch, ResolutionMethod.EXTERNAL_IMPORT);
        }
        return MemberOutcome.unresolved("METHOD_NOT_FOUND");
    }

    private static MemberOutcome findMethodInHierarchy(
            SemanticSymbol startType,
            String methodName,
            int arity,
            boolean includeStartType,
            ImportScope importScope,
            VersionSymbolIndex index) {
        Set<String> visited = new HashSet<>();
        List<SemanticSymbol> queue = new ArrayList<>();
        if (includeStartType) {
            queue.add(startType);
        } else {
            visited.add(startType.symbolKey());
            queue.addAll(resolveSuperTypes(startType, importScope, index));
        }

        for (int i = 0; i < queue.size(); i++) {
            SemanticSymbol cur = queue.get(i);
            if (!visited.add(cur.symbolKey())) {
                continue;
            }
            List<SemanticSymbol> matches = index.findMethods(cur.symbolKey(), methodName, arity);
            if (matches.size() == 1) {
                ResolutionMethod method = cur.symbolKey().equals(startType.symbolKey())
                        ? ResolutionMethod.MEMBER_LOOKUP
                        : ResolutionMethod.INHERITANCE_LOOKUP;
                return MemberOutcome.resolved(matches.get(0).symbolKey(), method);
            }
            if (matches.size() > 1) {
                return MemberOutcome.ambiguous(
                        matches.stream().map(SemanticSymbol::symbolKey).sorted(Comparator.naturalOrder()).toList(),
                        "SAME_ARITY_METHOD_OVERLOAD");
            }
            queue.addAll(resolveSuperTypes(cur, importScope, index));
        }
        return null;
    }

    private static Optional<SemanticSymbol> findFieldInHierarchy(
            SemanticSymbol startType,
            String fieldName,
            boolean includeStartType,
            ImportScope importScope,
            VersionSymbolIndex index) {
        Set<String> visited = new HashSet<>();
        List<SemanticSymbol> queue = new ArrayList<>();
        if (includeStartType) {
            queue.add(startType);
        } else {
            visited.add(startType.symbolKey());
            queue.addAll(resolveSuperTypes(startType, importScope, index));
        }

        for (int i = 0; i < queue.size(); i++) {
            SemanticSymbol cur = queue.get(i);
            if (!visited.add(cur.symbolKey())) {
                continue;
            }
            Optional<SemanticSymbol> field = index.findField(cur.symbolKey(), fieldName);
            if (field.isPresent()) {
                return field;
            }
            queue.addAll(resolveSuperTypes(cur, importScope, index));
        }
        return Optional.empty();
    }

    private static List<SemanticSymbol> resolveSuperTypes(
            SemanticSymbol typeSymbol, ImportScope importScope, VersionSymbolIndex index) {
        if (typeSymbol.extendsTypes().isEmpty()) {
            return List.of();
        }
        List<SemanticSymbol> supers = new ArrayList<>();
        for (String ext : typeSymbol.extendsTypes()) {
            TypeOutcome outcome = TypeResolver.resolveType(ext, typeSymbol.symbolKey(), importScope, index);
            if (outcome.symbol() != null) {
                supers.add(outcome.symbol());
            }
        }
        return supers;
    }

    private static boolean isSimpleIdentifier(String s) {
        if (s.isEmpty() || !Character.isJavaIdentifierStart(s.charAt(0))) {
            return false;
        }
        for (int i = 1; i < s.length(); i++) {
            if (!Character.isJavaIdentifierPart(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDottedIdentifier(String s) {
        if (s.isEmpty()) {
            return false;
        }
        String[] parts = s.split("\\.", -1);
        for (String part : parts) {
            if (!isSimpleIdentifier(part)) {
                return false;
            }
        }
        return true;
    }

    record MemberOutcome(
            ResolutionStatus status,
            ResolutionMethod method,
            String targetSymbolKey,
            String externalFqn,
            List<String> candidateKeys,
            String diagnosticCode) {

        static MemberOutcome resolved(String targetSymbolKey, ResolutionMethod method) {
            return new MemberOutcome(ResolutionStatus.RESOLVED, method, targetSymbolKey, null, List.of(), null);
        }

        static MemberOutcome external(String externalFqn, ResolutionMethod method) {
            return new MemberOutcome(ResolutionStatus.EXTERNAL, method, null, externalFqn, List.of(), null);
        }

        static MemberOutcome ambiguous(List<String> candidateKeys, String diagnosticCode) {
            return new MemberOutcome(
                    ResolutionStatus.AMBIGUOUS, ResolutionMethod.NONE, null, null, candidateKeys, diagnosticCode);
        }

        static MemberOutcome unresolved(String diagnosticCode) {
            return new MemberOutcome(
                    ResolutionStatus.UNRESOLVED, ResolutionMethod.NONE, null, null, List.of(), diagnosticCode);
        }
    }
}
