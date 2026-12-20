package dev.quill.engine.graph.resolution;

import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable, version-scoped in-memory symbol index supporting O(1)/O(log N) lookups
 * for deterministic cross-file reference resolution.
 */
public final class VersionSymbolIndex {

    private final String repositoryId;
    private final String repositoryVersionId;
    private final Map<String, SemanticSymbol> bySymbolKey;
    private final Map<String, SemanticSymbol> typesByQualifiedName;
    private final Map<String, Map<String, SemanticSymbol>> typesByPackageAndSimpleName;
    private final Map<String, Map<String, SemanticSymbol>> nestedTypesByParentKey;
    private final Map<String, Map<String, SemanticSymbol>> fieldsByOwnerKey;
    private final Map<String, Map<String, Map<Integer, List<SemanticSymbol>>>> methodsByOwnerKey;
    private final Map<String, Map<Integer, List<SemanticSymbol>>> constructorsByOwnerKey;
    private final Set<String> knownPackages;

    private VersionSymbolIndex(
            String repositoryId,
            String repositoryVersionId,
            Map<String, SemanticSymbol> bySymbolKey,
            Map<String, SemanticSymbol> typesByQualifiedName,
            Map<String, Map<String, SemanticSymbol>> typesByPackageAndSimpleName,
            Map<String, Map<String, SemanticSymbol>> nestedTypesByParentKey,
            Map<String, Map<String, SemanticSymbol>> fieldsByOwnerKey,
            Map<String, Map<String, Map<Integer, List<SemanticSymbol>>>> methodsByOwnerKey,
            Map<String, Map<Integer, List<SemanticSymbol>>> constructorsByOwnerKey,
            Set<String> knownPackages) {
        this.repositoryId = repositoryId;
        this.repositoryVersionId = repositoryVersionId;
        this.bySymbolKey = Collections.unmodifiableMap(bySymbolKey);
        this.typesByQualifiedName = Collections.unmodifiableMap(typesByQualifiedName);
        this.typesByPackageAndSimpleName = Collections.unmodifiableMap(typesByPackageAndSimpleName);
        this.nestedTypesByParentKey = Collections.unmodifiableMap(nestedTypesByParentKey);
        this.fieldsByOwnerKey = Collections.unmodifiableMap(fieldsByOwnerKey);
        this.methodsByOwnerKey = Collections.unmodifiableMap(methodsByOwnerKey);
        this.constructorsByOwnerKey = Collections.unmodifiableMap(constructorsByOwnerKey);
        this.knownPackages = Collections.unmodifiableSet(knownPackages);
    }

    /**
     * Builds an index for a single repository version from unannotated {@link SemanticSymbol} records.
     */
    public static VersionSymbolIndex build(String repositoryVersionId, List<SemanticSymbol> symbols) {
        if (repositoryVersionId == null || repositoryVersionId.isBlank()) {
            throw new IllegalArgumentException("repositoryVersionId must not be blank");
        }
        Objects.requireNonNull(symbols, "symbols must not be null");
        List<VersionedSymbol> wrapped = new ArrayList<>(symbols.size());
        for (SemanticSymbol sym : symbols) {
            Objects.requireNonNull(sym, "symbol must not be null");
            wrapped.add(new VersionedSymbol("default-repo", repositoryVersionId, sym));
        }
        return build("default-repo", repositoryVersionId, wrapped);
    }

    /**
     * Builds an index for a single repository and repository version, rejecting any symbol
     * belonging to a different repository or repository version.
     */
    public static VersionSymbolIndex build(
            String repositoryId,
            String repositoryVersionId,
            List<VersionedSymbol> symbols) {
        if (repositoryId == null || repositoryId.isBlank()) {
            throw new IllegalArgumentException("repositoryId must not be blank");
        }
        if (repositoryVersionId == null || repositoryVersionId.isBlank()) {
            throw new IllegalArgumentException("repositoryVersionId must not be blank");
        }
        Objects.requireNonNull(symbols, "symbols must not be null");

        Map<String, SemanticSymbol> byKey = new HashMap<>(Math.max(16, symbols.size() * 2));
        Map<String, SemanticSymbol> typesByFqn = new HashMap<>();
        Map<String, Map<String, SemanticSymbol>> typesByPkg = new HashMap<>();
        Map<String, Map<String, SemanticSymbol>> nestedTypes = new HashMap<>();
        Map<String, Map<String, SemanticSymbol>> fields = new HashMap<>();
        Map<String, Map<String, Map<Integer, List<SemanticSymbol>>>> methods = new HashMap<>();
        Map<String, Map<Integer, List<SemanticSymbol>>> ctors = new HashMap<>();
        Set<String> packages = new HashSet<>();

        for (VersionedSymbol vs : symbols) {
            Objects.requireNonNull(vs, "versionedSymbol must not be null");
            if (!repositoryId.equals(vs.repositoryId())) {
                throw new IllegalArgumentException(
                        "Cross-repository symbol rejected: expected repositoryId=" + repositoryId
                                + " but found " + vs.repositoryId());
            }
            if (!repositoryVersionId.equals(vs.repositoryVersionId())) {
                throw new IllegalArgumentException(
                        "Cross-version symbol rejected: expected repositoryVersionId=" + repositoryVersionId
                                + " but found " + vs.repositoryVersionId());
            }
            SemanticSymbol sym = vs.symbol();
            SemanticSymbol prev = byKey.putIfAbsent(sym.symbolKey(), sym);
            if (prev != null) {
                continue;
            }

            switch (sym.kind()) {
                case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> indexType(
                        sym, typesByFqn, typesByPkg, nestedTypes, packages);
                case FIELD -> {
                    if (sym.parentSymbolKey() != null) {
                        fields.computeIfAbsent(sym.parentSymbolKey(), k -> new HashMap<>())
                                .putIfAbsent(sym.simpleName(), sym);
                    }
                }
                case METHOD -> {
                    if (sym.parentSymbolKey() != null) {
                        int arity = extractArity(sym.canonicalSignature());
                        methods.computeIfAbsent(sym.parentSymbolKey(), k -> new HashMap<>())
                                .computeIfAbsent(sym.simpleName(), k -> new HashMap<>())
                                .computeIfAbsent(arity, k -> new ArrayList<>())
                                .add(sym);
                    }
                }
                case CONSTRUCTOR -> {
                    if (sym.parentSymbolKey() != null) {
                        int arity = extractArity(sym.canonicalSignature());
                        ctors.computeIfAbsent(sym.parentSymbolKey(), k -> new HashMap<>())
                                .computeIfAbsent(arity, k -> new ArrayList<>())
                                .add(sym);
                    }
                }
            }
        }

        // Freeze and sort member lists deterministically by symbolKey
        Comparator<SemanticSymbol> bySymbolKeyOrder = Comparator.comparing(SemanticSymbol::symbolKey);
        for (var ownerEntry : methods.values()) {
            for (var nameEntry : ownerEntry.values()) {
                for (var arityEntry : nameEntry.entrySet()) {
                    arityEntry.getValue().sort(bySymbolKeyOrder);
                    arityEntry.setValue(List.copyOf(arityEntry.getValue()));
                }
            }
        }
        for (var ownerEntry : ctors.values()) {
            for (var arityEntry : ownerEntry.entrySet()) {
                arityEntry.getValue().sort(bySymbolKeyOrder);
                arityEntry.setValue(List.copyOf(arityEntry.getValue()));
            }
        }

        return new VersionSymbolIndex(
                repositoryId,
                repositoryVersionId,
                byKey,
                typesByFqn,
                typesByPkg,
                nestedTypes,
                fields,
                methods,
                ctors,
                packages);
    }

    private static void indexType(
            SemanticSymbol sym,
            Map<String, SemanticSymbol> typesByFqn,
            Map<String, Map<String, SemanticSymbol>> typesByPkg,
            Map<String, Map<String, SemanticSymbol>> nestedTypes,
            Set<String> packages) {
        typesByFqn.putIfAbsent(sym.qualifiedName(), sym);
        if (sym.parentSymbolKey() != null) {
            nestedTypes.computeIfAbsent(sym.parentSymbolKey(), k -> new HashMap<>())
                    .putIfAbsent(sym.simpleName(), sym);
        } else {
            String pkg = extractPackageName(sym.qualifiedName());
            if (!pkg.isEmpty()) {
                packages.add(pkg);
            }
            typesByPkg.computeIfAbsent(pkg, k -> new HashMap<>())
                    .putIfAbsent(sym.simpleName(), sym);
        }
    }

    public String repositoryId() {
        return repositoryId;
    }

    public String repositoryVersionId() {
        return repositoryVersionId;
    }

    public boolean isEmpty() {
        return bySymbolKey.isEmpty();
    }

    public int size() {
        return bySymbolKey.size();
    }

    public Optional<SemanticSymbol> findBySymbolKey(String symbolKey) {
        return Optional.ofNullable(bySymbolKey.get(symbolKey));
    }

    public Optional<SemanticSymbol> findTypeByQualifiedName(String qualifiedName) {
        return Optional.ofNullable(typesByQualifiedName.get(qualifiedName));
    }

    public Optional<SemanticSymbol> findTopLevelType(String packageName, String simpleName) {
        String pkg = packageName == null ? "" : packageName;
        Map<String, SemanticSymbol> map = typesByPackageAndSimpleName.get(pkg);
        return map == null ? Optional.empty() : Optional.ofNullable(map.get(simpleName));
    }

    public Optional<SemanticSymbol> findNestedType(String parentTypeSymbolKey, String simpleName) {
        Map<String, SemanticSymbol> map = nestedTypesByParentKey.get(parentTypeSymbolKey);
        return map == null ? Optional.empty() : Optional.ofNullable(map.get(simpleName));
    }

    public Optional<SemanticSymbol> findField(String ownerTypeSymbolKey, String fieldName) {
        Map<String, SemanticSymbol> map = fieldsByOwnerKey.get(ownerTypeSymbolKey);
        return map == null ? Optional.empty() : Optional.ofNullable(map.get(fieldName));
    }

    public List<SemanticSymbol> findMethods(String ownerTypeSymbolKey, String methodName, int arity) {
        Map<String, Map<Integer, List<SemanticSymbol>>> byName = methodsByOwnerKey.get(ownerTypeSymbolKey);
        if (byName == null) {
            return List.of();
        }
        Map<Integer, List<SemanticSymbol>> byArity = byName.get(methodName);
        if (byArity == null) {
            return List.of();
        }
        return byArity.getOrDefault(arity, List.of());
    }

    public List<SemanticSymbol> findConstructors(String ownerTypeSymbolKey, int arity) {
        Map<Integer, List<SemanticSymbol>> byArity = constructorsByOwnerKey.get(ownerTypeSymbolKey);
        if (byArity == null) {
            return List.of();
        }
        return byArity.getOrDefault(arity, List.of());
    }

    public boolean hasAnyExplicitConstructor(String ownerTypeSymbolKey) {
        Map<Integer, List<SemanticSymbol>> byArity = constructorsByOwnerKey.get(ownerTypeSymbolKey);
        return byArity != null && !byArity.isEmpty();
    }

    public boolean hasPackage(String packageName) {
        return packageName != null && knownPackages.contains(packageName);
    }

    public static boolean isTypeKind(JavaDeclarationKind kind) {
        return kind == JavaDeclarationKind.CLASS
                || kind == JavaDeclarationKind.INTERFACE
                || kind == JavaDeclarationKind.ENUM
                || kind == JavaDeclarationKind.RECORD
                || kind == JavaDeclarationKind.ANNOTATION;
    }

    static String extractPackageName(String qualifiedName) {
        int lastDot = qualifiedName.lastIndexOf('.');
        return lastDot > 0 ? qualifiedName.substring(0, lastDot) : "";
    }

    /**
     * Extracts parameter arity from {@code canonicalSignature} using bracket-depth tracking
     * so generic commas like {@code Map<String,List<Integer>>} count as one parameter.
     */
    static int extractArity(String canonicalSignature) {
        if (canonicalSignature == null) {
            return 0;
        }
        int openParen = canonicalSignature.indexOf('(');
        int closeParen = canonicalSignature.lastIndexOf(')');
        if (openParen < 0 || closeParen <= openParen) {
            return 0;
        }
        String inside = canonicalSignature.substring(openParen + 1, closeParen).trim();
        if (inside.isEmpty()) {
            return 0;
        }
        int count = 1;
        int angleDepth = 0;
        int parenDepth = 0;
        for (int i = 0; i < inside.length(); i++) {
            char c = inside.charAt(i);
            if (c == '<') {
                angleDepth++;
            } else if (c == '>' && angleDepth > 0) {
                angleDepth--;
            } else if (c == '(') {
                parenDepth++;
            } else if (c == ')' && parenDepth > 0) {
                parenDepth--;
            } else if (c == ',' && angleDepth == 0 && parenDepth == 0) {
                count++;
            }
        }
        return count;
    }
}
