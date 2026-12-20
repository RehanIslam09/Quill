package dev.quill.engine.graph.resolution;

import dev.quill.engine.indexer.ast.reference.ImportDirective;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable per-file import and package scope built from {@link ImportDirective} entries.
 */
final class ImportScope {

    private final String packageName;
    private final Map<String, List<String>> explicitTypeImports;
    private final List<String> wildcardPackages;
    private final Map<String, List<String>> explicitStaticImports;
    private final List<String> wildcardStaticTypes;

    private ImportScope(
            String packageName,
            Map<String, List<String>> explicitTypeImports,
            List<String> wildcardPackages,
            Map<String, List<String>> explicitStaticImports,
            List<String> wildcardStaticTypes) {
        this.packageName = packageName == null ? "" : packageName;
        this.explicitTypeImports = Collections.unmodifiableMap(explicitTypeImports);
        this.wildcardPackages = List.copyOf(wildcardPackages);
        this.explicitStaticImports = Collections.unmodifiableMap(explicitStaticImports);
        this.wildcardStaticTypes = List.copyOf(wildcardStaticTypes);
    }

    static ImportScope from(String packageName, List<ImportDirective> imports) {
        Map<String, List<String>> explicitTypes = new LinkedHashMap<>();
        Set<String> wildcardPkgs = new LinkedHashSet<>();
        Map<String, List<String>> explicitStatics = new LinkedHashMap<>();
        Set<String> wildcardStaticTypeSet = new LinkedHashSet<>();

        for (ImportDirective imp : imports) {
            String target = imp.importedName();
            if (!imp.isStatic()) {
                if (imp.isWildcard()) {
                    String pkg = stripWildcard(target);
                    if (!pkg.isEmpty()) {
                        wildcardPkgs.add(pkg);
                    }
                } else {
                    String simple = simpleNameOf(target);
                    explicitTypes.computeIfAbsent(simple, k -> new ArrayList<>()).add(target);
                }
            } else {
                if (imp.isWildcard()) {
                    String ownerType = stripWildcard(target);
                    if (!ownerType.isEmpty()) {
                        wildcardStaticTypeSet.add(ownerType);
                    }
                } else {
                    String member = simpleNameOf(target);
                    explicitStatics.computeIfAbsent(member, k -> new ArrayList<>()).add(target);
                }
            }
        }

        return new ImportScope(
                packageName,
                explicitTypes,
                new ArrayList<>(wildcardPkgs),
                explicitStatics,
                new ArrayList<>(wildcardStaticTypeSet));
    }

    String packageName() {
        return packageName;
    }

    List<String> explicitTypeCandidates(String simpleName) {
        return explicitTypeImports.getOrDefault(simpleName, List.of());
    }

    List<String> wildcardPackages() {
        return wildcardPackages;
    }

    List<String> explicitStaticCandidates(String memberName) {
        return explicitStaticImports.getOrDefault(memberName, List.of());
    }

    List<String> wildcardStaticTypes() {
        return wildcardStaticTypes;
    }

    Optional<String> findExplicitTypeImport(String simpleName) {
        List<String> matches = explicitTypeCandidates(simpleName);
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    private static String stripWildcard(String target) {
        return target.endsWith(".*") ? target.substring(0, target.length() - 2) : target;
    }

    private static String simpleNameOf(String qualified) {
        int lastDot = qualified.lastIndexOf('.');
        return lastDot >= 0 ? qualified.substring(lastDot + 1) : qualified;
    }
}
