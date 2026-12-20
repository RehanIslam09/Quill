# Phase 2E.2 — Deterministic Cross-File Reference Resolution

> **Status:** Implemented & Validated  
> **Module:** `engines/dependency-graph` (`quill-dependency-graph`)  
> **Scope:** Pure-Java deterministic resolution of Phase 2E.1 `ExtractedFileReferences` against Phase 2D `SemanticSymbol` records (no persistence, no `dependency_edges` emission, no Spring, no SCIP/LLM)

---

## 1. Architecture & Module Separation

`engines/dependency-graph` consumes `SemanticSymbol` and `ExtractedFileReferences` from `engines/code-indexer` (`quill-code-indexer`) with zero Spring or JDBC dependencies:

- `VersionSymbolIndex`: Immutable, version-scoped in-memory index built once per `repositoryVersionId`. Rejects mixed-repository or mixed-version `VersionedSymbol` inputs.
- `ImportScope`: Immutable per-file package and import scope (`explicitTypeImports`, `wildcardPackages`, `explicitStaticImports`, `wildcardStaticTypes`).
- `TypeResolver`: Deterministic type resolution following strict Java precedence.
- `MemberResolver`: Deterministic method, constructor, field, static-import, and method-reference resolution with cycle-safe `EXTENDS` inheritance walks.
- `DeterministicReferenceResolver`: Orchestrates `ImportScope`, `TypeResolver`, and `MemberResolver`, producing `FileResolutionResult` and reconciled `ResolutionSummary`.

---

## 2. Index Structure (`VersionSymbolIndex`)

Built in O(N) over N symbols with compact hash maps:
- `bySymbolKey`: `symbolKey -> SemanticSymbol`
- `typesByQualifiedName`: `qualifiedName -> SemanticSymbol`
- `typesByPackageAndSimpleName`: `packageName -> simpleName -> SemanticSymbol`
- `nestedTypesByParentKey`: `parentSymbolKey -> simpleName -> SemanticSymbol`
- `fieldsByOwnerKey`: `ownerTypeKey -> fieldName -> SemanticSymbol`
- `methodsByOwnerKey`: `ownerTypeKey -> methodName -> arity -> sorted List<SemanticSymbol>`
- `constructorsByOwnerKey`: `ownerTypeKey -> arity -> sorted List<SemanticSymbol>`
- `knownPackages`: `Set<String>` of packages present in the repository version

Method and constructor arities are extracted from `canonicalSignature` using bracket-depth-aware parameter parsing (`<...>` and `(...)` depth tracking).

---

## 3. Resolution Precedence & Methods

### Type Resolution Precedence
1. **Fully qualified name** (`FULLY_QUALIFIED_NAME`)
2. **Enclosing / nested type** walking up `parentSymbolKey` (`ENCLOSING_TYPE`)
3. **Explicit single-type import** (`EXPLICIT_IMPORT`)
4. **Same-package type** (`SAME_PACKAGE`)
5. **Wildcard imports** (`WILDCARD_IMPORT`) — multiple matches produce `AMBIGUOUS`
6. **`java.lang` standard types** (`JAVA_LANG` -> `EXTERNAL`)
7. **Known external namespaces** (`EXTERNAL_NAMESPACE` / `EXTERNAL_IMPORT` -> `EXTERNAL`)

### Member & Receiver Resolution
- Unqualified / `this` calls & fields: enclosing type + cycle-safe `EXTENDS` ancestors (`MEMBER_LOOKUP` / `INHERITANCE_LOOKUP`), falling back to `STATIC_IMPORT` for unqualified calls.
- `super` calls & fields: `EXTENDS` ancestors only (`INHERITANCE_LOOKUP` / `CONSTRUCTOR_LOOKUP`).
- Declared field receivers (`repo.save(x)`): resolves `repo`'s declared field type -> resolves `save` on target type (`RECEIVER_FIELD_TYPE_LOOKUP`).
- Static type receivers (`Utils.helper()`): resolves `Utils` as type -> resolves member (`MEMBER_LOOKUP`).
- Constructor calls (`new Foo(x)`): resolves `Foo` -> matches constructor by arity (`CONSTRUCTOR_LOOKUP`), or `Foo`'s class symbol when `arity == 0` and no explicit constructors exist.

---

## 4. Ambiguity, External & Unsupported Handling

- **Ambiguity (`AMBIGUOUS`):** Conflicting wildcard imports or multiple same-arity overloads preserve deterministically sorted `candidateTargetSymbolKeys` and set `resolvedTargetSymbolKey = null`.
- **External (`EXTERNAL`):** `java.lang.*`, known external prefixes (`java.`, `javax.`, `jakarta.`, `org.springframework.`, etc.), and explicit imports outside the repository index when non-empty are recorded with `externalFqn` without fabricating `SemanticSymbol` records.
- **Unresolved (`UNRESOLVED`):** Unknown receiver types (local variables, method parameters, chained calls `a.b().c()`, `var`), missing types, and empty symbol indexes are preserved with explicit `diagnosticCode`.
- **Unsupported (`UNSUPPORTED`):** Package-level wildcard `IMPORT` candidates (`WILDCARD_IMPORT_NOT_SINGLE_SYMBOL`).

---

## 5. Determinism Guarantees

- All member overload lists in `VersionSymbolIndex` and `candidateTargetSymbolKeys` in `ReferenceResolution` are sorted by `symbolKey`.
- `FileResolutionResult.resolutions()` preserves exact input candidate order.
- Zero `HashMap` iteration order dependence, zero random IDs, and zero arbitrary first-match selection.

---

## 6. Performance Characteristics

Validated in `IsolationDeterminismAndBenchmarkTest.benchmarksSyntheticLargeRepositoryIndexAndResolutionThroughput` on 50,000 symbols (10,000 classes) and 100,000 `CALL` candidates. Both index construction and 100k-candidate resolution complete in well under 1 second in-process on Java 21.

---

## 7. Known Limitations & Missing Metadata

1. **Method parameter names:** `SemanticSymbol` stores parameter types in `canonicalSignature` (e.g., `process(PaymentRepository)`), not parameter names (`repository`). Calls on method parameters (when not shadowed by a class field) return `UNRESOLVED` (`UNKNOWN_RECEIVER_TYPE`).
2. **Local variables & chained expressions:** Phase 2D does not persist local variable types; `localVar.foo()` and `a.b().c()` return `UNRESOLVED` (`UNKNOWN_RECEIVER_TYPE`).
3. **Same-arity overloads:** Without argument type inference, multiple methods/constructors with the same name and arity return `AMBIGUOUS` (`SAME_ARITY_METHOD_OVERLOAD`).

---

## 8. Deferred Work

- Phase 2E.3: `V7` Flyway migration (`symbol_references`), JDBC persistence, and `dependency_edges` generation.
- Phase 2E.4: Incremental cross-file invalidation and `BlastRadiusAnalyzer` recursive CTE implementation.
- Phase 2E.5+: Optional sandboxed `scip-java` enrichment.
