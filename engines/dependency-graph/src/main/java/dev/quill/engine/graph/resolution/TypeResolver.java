package dev.quill.engine.graph.resolution;

import dev.quill.engine.indexer.symbol.SemanticSymbol;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Deterministic Java type resolver implementing strict precedence:
 * FQN -> Enclosing/Nested Type -> Explicit Import -> Same Package -> Wildcard Imports -> java.lang.
 */
final class TypeResolver {

    private static final Set<String> JAVA_LANG_TYPES = Set.of(
            "Appendable", "AutoCloseable", "Boolean", "Byte", "Character", "CharSequence",
            "Class", "Cloneable", "Comparable", "Double", "Enum", "Error", "Exception",
            "Float", "FunctionalInterface", "Integer", "Iterable", "Long", "Math",
            "Number", "Object", "Override", "Process", "Record", "Runnable",
            "RuntimeException", "Short", "StackTraceElement", "String", "StringBuffer",
            "StringBuilder", "SuppressWarnings", "System", "Thread", "Throwable",
            "UnsupportedOperationException", "Void", "Deprecated",
            "IllegalArgumentException", "IllegalStateException", "NullPointerException"
    );

    private static final List<String> KNOWN_EXTERNAL_PREFIXES = List.of(
            "java.", "javax.", "jakarta.",
            "org.springframework.", "org.junit.", "org.mockito.",
            "org.slf4j.", "ch.qos.logback.", "lombok.",
            "com.fasterxml.jackson.", "io.micrometer.",
            "org.apache.", "com.google."
    );

    private TypeResolver() {
    }

    static TypeOutcome resolveType(
            String rawTypeName,
            String enclosingSymbolKey,
            ImportScope importScope,
            VersionSymbolIndex index) {
        String typeName = stripTypeWrapper(rawTypeName);
        if (typeName.isEmpty()) {
            return TypeOutcome.unresolved("EMPTY_TYPE_NAME");
        }

        // 1. Fully qualified name (contains '.')
        if (typeName.contains(".")) {
            Optional<SemanticSymbol> exact = index.findTypeByQualifiedName(typeName);
            if (exact.isPresent()) {
                return TypeOutcome.resolved(exact.get(), ResolutionMethod.FULLY_QUALIFIED_NAME);
            }
            // Could also be Outer.Inner relative to enclosing/import/same-package
            int firstDot = typeName.indexOf('.');
            String head = typeName.substring(0, firstDot);
            String tail = typeName.substring(firstDot + 1);
            TypeOutcome headOutcome = resolveSimpleType(head, enclosingSymbolKey, importScope, index);
            if (headOutcome.symbol() != null) {
                Optional<SemanticSymbol> nested = index.findTypeByQualifiedName(
                        headOutcome.symbol().qualifiedName() + "." + tail);
                if (nested.isPresent()) {
                    return TypeOutcome.resolved(nested.get(), headOutcome.method());
                }
            }
            if (isExternalNamespace(typeName, index)) {
                return TypeOutcome.external(typeName, ResolutionMethod.EXTERNAL_NAMESPACE);
            }
            return TypeOutcome.unresolved("TYPE_NOT_FOUND");
        }

        return resolveSimpleType(typeName, enclosingSymbolKey, importScope, index);
    }

    private static TypeOutcome resolveSimpleType(
            String simpleName,
            String enclosingSymbolKey,
            ImportScope importScope,
            VersionSymbolIndex index) {
        // 2. Enclosing type or nested type within enclosing type hierarchy
        Optional<SemanticSymbol> enclosingType = findEnclosingType(enclosingSymbolKey, index);
        if (enclosingType.isPresent()) {
            SemanticSymbol cur = enclosingType.get();
            while (cur != null) {
                if (simpleName.equals(cur.simpleName())) {
                    return TypeOutcome.resolved(cur, ResolutionMethod.ENCLOSING_TYPE);
                }
                Optional<SemanticSymbol> nested = index.findNestedType(cur.symbolKey(), simpleName);
                if (nested.isPresent()) {
                    return TypeOutcome.resolved(nested.get(), ResolutionMethod.ENCLOSING_TYPE);
                }
                cur = cur.parentSymbolKey() != null
                        ? index.findBySymbolKey(cur.parentSymbolKey()).orElse(null)
                        : null;
            }
        }

        // 3. Explicit single-type import
        List<String> explicitMatches = importScope.explicitTypeCandidates(simpleName);
        if (explicitMatches.size() > 1) {
            List<String> resolvedKeys = resolveAllKeys(explicitMatches, index);
            if (resolvedKeys.size() >= 2) {
                return TypeOutcome.ambiguous(resolvedKeys, "CONFLICTING_EXPLICIT_IMPORTS");
            }
            return TypeOutcome.unresolved("CONFLICTING_EXPLICIT_IMPORTS");
        }
        if (explicitMatches.size() == 1) {
            String fqn = explicitMatches.get(0);
            Optional<SemanticSymbol> sym = index.findTypeByQualifiedName(fqn);
            if (sym.isPresent()) {
                return TypeOutcome.resolved(sym.get(), ResolutionMethod.EXPLICIT_IMPORT);
            }
            if (isExternalNamespace(fqn, index) || !index.isEmpty()) {
                return TypeOutcome.external(fqn, ResolutionMethod.EXTERNAL_IMPORT);
            }
            return TypeOutcome.unresolved("IMPORTED_TYPE_NOT_FOUND");
        }

        // 4. Same-package type
        Optional<SemanticSymbol> samePkg = index.findTopLevelType(importScope.packageName(), simpleName);
        if (samePkg.isPresent()) {
            return TypeOutcome.resolved(samePkg.get(), ResolutionMethod.SAME_PACKAGE);
        }

        // 5. Wildcard imports
        Set<SemanticSymbol> wildcardMatches = new LinkedHashSet<>();
        for (String pkg : importScope.wildcardPackages()) {
            index.findTopLevelType(pkg, simpleName).ifPresent(wildcardMatches::add);
        }
        if (wildcardMatches.size() == 1) {
            return TypeOutcome.resolved(wildcardMatches.iterator().next(), ResolutionMethod.WILDCARD_IMPORT);
        }
        if (wildcardMatches.size() > 1) {
            List<String> keys = wildcardMatches.stream()
                    .map(SemanticSymbol::symbolKey)
                    .sorted()
                    .toList();
            return TypeOutcome.ambiguous(keys, "CONFLICTING_WILDCARD_IMPORTS");
        }

        // 6. java.lang standard types
        if (JAVA_LANG_TYPES.contains(simpleName)) {
            return TypeOutcome.external("java.lang." + simpleName, ResolutionMethod.JAVA_LANG);
        }

        return TypeOutcome.unresolved(index.isEmpty() ? "EMPTY_SYMBOL_INDEX" : "TYPE_NOT_FOUND");
    }

    static Optional<SemanticSymbol> findEnclosingType(String enclosingSymbolKey, VersionSymbolIndex index) {
        if (enclosingSymbolKey == null) {
            return Optional.empty();
        }
        SemanticSymbol cur = index.findBySymbolKey(enclosingSymbolKey).orElse(null);
        while (cur != null && !VersionSymbolIndex.isTypeKind(cur.kind())) {
            cur = cur.parentSymbolKey() != null
                    ? index.findBySymbolKey(cur.parentSymbolKey()).orElse(null)
                    : null;
        }
        return Optional.ofNullable(cur);
    }

    static boolean isExternalNamespace(String fqn, VersionSymbolIndex index) {
        for (String prefix : KNOWN_EXTERNAL_PREFIXES) {
            if (fqn.startsWith(prefix)) {
                return true;
            }
        }
        if (!index.isEmpty()) {
            String pkg = VersionSymbolIndex.extractPackageName(fqn);
            if (!pkg.isEmpty() && !index.hasPackage(pkg) && index.findTypeByQualifiedName(fqn).isEmpty()) {
                return false;
            }
        }
        return false;
    }

    static String stripTypeWrapper(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        int angle = s.indexOf('<');
        if (angle >= 0) {
            s = s.substring(0, angle).trim();
        }
        while (s.endsWith("[]")) {
            s = s.substring(0, s.length() - 2).trim();
        }
        if (s.endsWith("...")) {
            s = s.substring(0, s.length() - 3).trim();
        }
        return s;
    }

    private static List<String> resolveAllKeys(List<String> fqns, VersionSymbolIndex index) {
        List<String> keys = new ArrayList<>();
        for (String fqn : fqns) {
            index.findTypeByQualifiedName(fqn).ifPresent(sym -> keys.add(sym.symbolKey()));
        }
        keys.sort(Comparator.naturalOrder());
        return keys;
    }

    record TypeOutcome(
            ResolutionStatus status,
            ResolutionMethod method,
            SemanticSymbol symbol,
            String externalFqn,
            List<String> candidateKeys,
            String diagnosticCode) {

        static TypeOutcome resolved(SemanticSymbol symbol, ResolutionMethod method) {
            return new TypeOutcome(ResolutionStatus.RESOLVED, method, symbol, null, List.of(), null);
        }

        static TypeOutcome external(String fqn, ResolutionMethod method) {
            return new TypeOutcome(ResolutionStatus.EXTERNAL, method, null, fqn, List.of(), null);
        }

        static TypeOutcome ambiguous(List<String> keys, String diagnosticCode) {
            return new TypeOutcome(ResolutionStatus.AMBIGUOUS, ResolutionMethod.NONE, null, null, keys, diagnosticCode);
        }

        static TypeOutcome unresolved(String diagnosticCode) {
            return new TypeOutcome(
                    ResolutionStatus.UNRESOLVED, ResolutionMethod.NONE, null, null, List.of(), diagnosticCode);
        }
    }
}
