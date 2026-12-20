# Phase 2E — Cross-File Dependency Architecture & Resolution Design

> **Status:** Design & Architecture Plan (No Production Code or Migrations Implemented)  
> **Scope:** Phase 2E.0 — Architecture and Technical Design for Cross-File Java Dependency Extraction, Resolution, and Graph Persistence  
> **Related Decision:** [ADR-003-CROSS-FILE-DEPENDENCY-RESOLUTION.md](../engineering-decisions/ADR-003-CROSS-FILE-DEPENDENCY-RESOLUTION.md)

---

## 1. Current Architecture Audit

### 1.1 Existing Modules & Boundaries

Quill's current codebase enforces clean module separation:

- **`engines/code-indexer`** (`quill-code-indexer`): Plain Java library (no Spring, no JDBC). Houses Tree-sitter Java parsing (`JavaAstParser`, `TreeSitterJavaAstParser`, `TreeSitterJavaVisitor`), AST models, bounded batch extraction (`JavaBatchAstExtractor`, `JavaSourceInput`, `BatchJavaParseResult`), semantic symbol identity (`JavaSymbolIdentityGenerator`, `AstToSemanticSymbolMapper`, `SemanticSymbol`), and file discovery.
- **`engines/dependency-graph`** (`quill-dependency-graph`): Plain Java library. Currently contains placeholder/contract types:
  - `DependencyEdge(String sourceSymbolId, String targetSymbolId, DependencyEdgeType edgeType, double weight)` — rejects self-loops and enforces `weight` in `(0.0, 1.0]`.
  - `DependencyEdgeType` enum: `CALLS`, `EXTENDS`, `IMPLEMENTS`, `IMPORTS`, `TESTS`, `DEPENDS_ON`.
  - `BlastRadiusAnalyzer`: `List<DependencyEdge> analyzeImpact(String repositoryVersionId, Set<String> changedSymbolIds, int maxDepth)`.
- **`apps/workers`** (`quill-workers`): Spring Boot worker application. Orchestrates `PrWorkspaceLease`, `FileDiscoveryService`, `JavaAstExtractionService`, `PersistingJavaAstChunkConsumer`, `WorkerSymbolPersistenceRepository`, and `AnalyzePrPlaceholderHandler`.

### 1.2 Existing `symbols` Table & Phase 2D Capabilities

From migrations `V2__repository_snapshots_and_code_intelligence.sql` and `V6__semantic_symbol_identity_and_metadata.sql`, `symbols` already persists:

- Version scoping via `repository_version_id` and `file_id`, with composite uniqueness `uq_symbols_version_key (repository_version_id, symbol_key)` and `uq_symbols_id_version (id, repository_version_id)`.
- Parent-child nesting via `parent_symbol_id` (enforced within the same `repository_version_id`).
- Structural metadata: `symbol_kind`, `name`, `qualified_name`, `signature`, `canonical_signature`, `modifiers`, `annotations`, `type_parameters`, `return_type`, `extends_types`, `implements_types`, `throws_types`, `start_line`, `end_line`, `start_byte`, `end_byte`, `extraction_status`, `identity_version`.
- Optional `scip_symbol` column reserved for future SCIP correlation.

### 1.3 Gap Between Phase 2D and Phase 2E

Phase 2D extracts and persists **declarations** (types, constructors, methods, fields) and raw syntactic type strings (`extends_types`, `implements_types`, `return_type`, `throws_types`) on `symbols`, but:

1. No `import_declaration` or `package_declaration` reference map is persisted or passed to a resolver.
2. Method bodies, constructor bodies, field initializers, annotations, and type arguments are not walked for **reference sites** (calls, field accesses, `new` expressions, method references).
3. `dependency_edges` is empty; no cross-file resolution pipeline exists.

---

## 2. `dependency_edges` Schema Assessment

### 2.1 Existing `V2` Table Definition

In `V2__repository_snapshots_and_code_intelligence.sql`:

- Columns: `id`, `repository_version_id`, `source_symbol_id`, `target_symbol_id`, `edge_type`, `provenance`, `confidence`, `weight`, `created_at`.
- Constraints:
  - `edge_type CHECK ('CALLS', 'EXTENDS', 'IMPLEMENTS', 'IMPORTS', 'TESTS', 'DEPENDS_ON')`
  - `provenance CHECK ('SCIP', 'TREE_SITTER', 'DERIVED_CALL_GRAPH', 'HEURISTIC')`
  - `confidence` in `(0.0, 1.0]`, `weight` in `(0.0, 1.0]`
  - `chk_dependency_edges_no_self_loop` (`source_symbol_id <> target_symbol_id`)
  - `uq_dependency_edges_unique (repository_version_id, source_symbol_id, target_symbol_id, edge_type)`
  - Composite foreign keys `fk_dependency_edges_source_version` and `fk_dependency_edges_target_version` referencing `symbols(id, repository_version_id)` with `ON DELETE CASCADE`.
  - Bidirectional indexes: `idx_dependency_edges_forward` and `idx_dependency_edges_reverse`.

### 2.2 What `dependency_edges` Can Represent Without Changes

- Version-scoped, deduplicated, directed internal symbol-to-symbol relationships (`CALLS`, `EXTENDS`, `IMPLEMENTS`, `IMPORTS`, `TESTS`, `DEPENDS_ON`).
- Automatic cascade cleanup when either `source_symbol_id`, `target_symbol_id`, or `repository_version_id` is deleted.
- Provenance tagging (`TREE_SITTER`, `SCIP`, `DERIVED_CALL_GRAPH`, `HEURISTIC`).

### 2.3 What `dependency_edges` Cannot Represent Without a Future `V7` Schema Change

1. **`UNRESOLVED`, `AMBIGUOUS`, `EXTERNAL`, or `UNSUPPORTED` references:** `target_symbol_id` is `NOT NULL` and FK-bound to `symbols(id, repository_version_id)`. Creating synthetic `symbols` rows for JDK or third-party Maven libraries would corrupt the repository symbol inventory.
2. **Source evidence spans and resolution explanations:** `uq_dependency_edges_unique` collapses multiple call sites (e.g., 5 calls from `A.foo()` to `B.bar()`) into a single edge row. Individual line/byte spans (`start_line`, `end_line`, `start_byte`, `end_byte`) and the exact resolution rule (`resolution_method`) cannot live solely on `dependency_edges`.
3. **File-level or import-level provenance when no enclosing declaration exists:** File-level `import` statements sit outside any class/method symbol; attaching them requires either file-scoped reference records or attributing them to the primary/top-level type(s) in the file.

### 2.4 Proposed `V7` Schema Addition (Future Implementation Milestone)

Introduce a `symbol_references` table as the **evidence-bearing reference ledger**, while keeping `dependency_edges` as the **deduplicated, resolved internal graph**:

```sql
-- Proposed V7 table (design only, not implemented in Phase 2E.0)
CREATE TABLE symbol_references (
    id                      UUID PRIMARY KEY,
    repository_version_id   UUID NOT NULL REFERENCES repository_versions(id) ON DELETE CASCADE,
    source_file_id          UUID NOT NULL,
    source_symbol_id        UUID NULL,        -- NULL for file-level import statements
    target_symbol_id        UUID NULL,        -- Populated only when resolution_status = 'RESOLVED'
    reference_kind          VARCHAR(40) NOT NULL, -- EXTENDS, IMPLEMENTS, CALL, CONSTRUCTOR_CALL, FIELD_ACCESS, TYPE_REF, ANNOTATION, IMPORT, THROWS
    candidate_target_name   TEXT NOT NULL,    -- Raw/normalized syntactic target (e.g., "PaymentRepository", "repo.process")
    qualifier_name          TEXT NULL,        -- Receiver or scope expression if present
    arity                   INT NULL,         -- Argument count for call/constructor sites
    resolution_status       VARCHAR(24) NOT NULL CHECK (resolution_status IN ('RESOLVED', 'UNRESOLVED', 'AMBIGUOUS', 'EXTERNAL', 'UNSUPPORTED')),
    resolution_method       VARCHAR(64) NULL, -- e.g., EXPLICIT_IMPORT, SAME_PACKAGE, FQN, ENCLOSING_TYPE, STDLIB_PREFIX
    candidate_symbol_ids    UUID[] NULL,      -- Non-empty when AMBIGUOUS
    external_fqn            TEXT NULL,        -- Best-effort FQN when EXTERNAL (e.g., java.util.List)
    start_line              INT NOT NULL,
    end_line                INT NOT NULL,
    start_byte              INT NOT NULL,
    end_byte                INT NOT NULL,
    provenance              VARCHAR(32) NOT NULL CHECK (provenance IN ('TREE_SITTER', 'SCIP', 'DERIVED_CALL_GRAPH', 'HEURISTIC')),
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_symref_file_version FOREIGN KEY (source_file_id, repository_version_id) REFERENCES files(id, repository_version_id) ON DELETE CASCADE,
    CONSTRAINT fk_symref_source_version FOREIGN KEY (source_symbol_id, repository_version_id) REFERENCES symbols(id, repository_version_id) ON DELETE CASCADE,
    CONSTRAINT fk_symref_target_version FOREIGN KEY (target_symbol_id, repository_version_id) REFERENCES symbols(id, repository_version_id) ON DELETE SET NULL
);
```

**Why `ON DELETE SET NULL` on `target_symbol_id`:** When a target file is re-indexed and its symbols are replaced, incoming `symbol_references` from unchanged files are not silently lost — their `target_symbol_id` becomes `NULL` (or is flagged for re-resolution) so the incremental resolver knows to re-evaluate them.

---

## 3. Dependency Model & Edge Taxonomy

### 3.1 Graph Edge Types (`dependency_edges.edge_type`)

| `edge_type` | Meaning | Source Symbol | Target Symbol |
|---|---|---|---|
| `EXTENDS` | Class inheritance or interface sub-typing | Class / Interface | Class / Interface |
| `IMPLEMENTS` | Class/enum/record implementing an interface | Class / Enum / Record | Interface |
| `IMPORTS` | Top-level type dependency declared via `import` | Primary type(s) in file | Imported type (or enclosing type for static import) |
| `CALLS` | Method, constructor, or `super`/`this` invocation, or method reference | Method / Constructor / Initializer / Field | Method / Constructor |
| `DEPENDS_ON` | Field type, parameter type, return type, `throws` type, generic bound/arg, annotation usage, field access | Type / Field / Method / Constructor | Type / Field / Annotation |
| `TESTS` | Test class/method targeting production type/method (derived in later heuristic/test-mapping phase) | Test Class / Method | Production Class / Method |

### 3.2 Classification of Java Reference Categories (A–D)

Every Java reference construct is classified into one of four capability tiers:
1. **Syntactically extractable** (Tree-sitter CST).
2. **Deterministically resolvable** using the repository symbol index + import/package scope.
3. **Requires additional type or compiler analysis** (local variable type inference, chained receivers, overload resolution by argument types).
4. **Fundamentally ambiguous** without full classpath/bytecode/runtime information (reflection, DI proxies, dynamic dispatch).

| Category | Construct | Tier | Handling in Phase 2E |
|---|---|---|---|
| **A. Type Relationships** | `class A extends B`, `class A implements I`, `interface I extends J`, nested types, `@Annotation`, enum/record `implements` | **1 & 2** | Extract via CST; resolve via import/package/enclosing-type scope -> `EXTENDS`, `IMPLEMENTS`, `DEPENDS_ON`. |
| **B. Imports** | Explicit `import a.b.C;`, static `import static a.b.C.m;`, wildcard `import a.b.*;`, static wildcard, same-package, FQN | **1 & 2** (explicit/FQN/same-pkg) / **2 with ambiguity check** (wildcards) | Build per-file `ImportScope`. Explicit/FQN resolve deterministically; wildcards check all repository types in imported package (`AMBIGUOUS` if >1 match across wildcards). |
| **C. Type References** | Field types, method return types, method/constructor parameter types, `throws` types, array component types, generic type arguments & bounds | **1 & 2** | Strip array/generic wrappers to constituent type names; resolve each type name -> `DEPENDS_ON`. Type variables (`T`, `R`) bound in enclosing class/method `type_parameters` are recognized as local type params (not cross-file edges). |
| **D. Method & Field References** | Unqualified `foo(a, b)` in same class/hierarchy | **1 & 2** (unique arity) / **3** (overloaded) | Resolve against enclosing class & resolved `EXTENDS` ancestors. Unique `(name, arity)` -> `CALLS`; multiple arity matches -> `AMBIGUOUS`. |
| **D. Method & Field References** | `new Foo(a)` constructor invocation | **1 & 2** | Resolve `Foo` type -> match constructor by arity -> `CALLS` (plus `DEPENDS_ON` if no-arg implicit constructor). |
| **D. Method & Field References** | `field.bar(x)` where `field` is a declared field of the enclosing class | **1 & 2** (when field type resolves) | Look up `field` on enclosing class -> get field's declared type -> resolve `bar` on target type by `(name, arity)`. |
| **D. Method & Field References** | `TypeName.staticMethod(x)` / `TypeName.STATIC_FIELD` | **1 & 2** | When receiver matches an imported/same-package/enclosing type name, resolve directly on that type. |
| **D. Method & Field References** | `localVar.bar()`, `param.bar()`, chained `a.b().c()`, `var x = ...`, lambdas, `this`/`super` across deep external hierarchies | **1 & 3 / 4** | Extract `candidate_target_name` + receiver; mark `UNRESOLVED` or `AMBIGUOUS` (or `EXTERNAL` if receiver type is known external). Never guess silently. |

---

## 4. Pipeline Architecture & Data Flow

```mermaid
flowchart LR
    A["Phase 2C: Tree-sitter CST"] --> B["Phase 2E.1: Reference Extractor (engines/code-indexer)"]
    B --> C["ExtractedFileReferences (Imports, Package, Enclosing Symbol, Reference Sites)"]
    C --> D["Phase 2E.2: Deterministic Resolver (engines/dependency-graph)"]
    E["Phase 2D: Versioned Symbol Index (PostgreSQL symbols)"] --> D
    D --> F["symbol_references (RESOLVED, UNRESOLVED, AMBIGUOUS, EXTERNAL)"]
    D --> G["dependency_edges (RESOLVED internal edges + confidence + provenance)"]
```

1. **Extraction (`engines/code-indexer`):** During the same Tree-sitter parse pass (or a dedicated reference visitor reusing the `TSTree`), extract `ExtractedFileReferences` containing `packageName`, ordered `ImportDirective` list, and `ReferenceCandidate` records anchored to their enclosing `symbol_key` and byte/line span. No database or Spring dependencies in `engines/code-indexer`.
2. **Symbol Index Snapshot (`apps/workers` -> `engines/dependency-graph`):** Load version-scoped symbol lookup tables for `repository_version_id` into an in-memory `VersionSymbolIndex` (or query batched/cached lookups for very large repos).
3. **Deterministic Resolution (`engines/dependency-graph`):** Pure Java resolver evaluates each `ReferenceCandidate` against the file's `ImportScope`, enclosing `SymbolScope`, and `VersionSymbolIndex`, producing `ResolvedReference` outcomes (`RESOLVED`, `UNRESOLVED`, `AMBIGUOUS`, `EXTERNAL`, `UNSUPPORTED`).
4. **Persistence (`apps/workers`):** Batch-upsert `symbol_references` and deduplicated `dependency_edges` inside a single repository-version transaction after `symbols` persistence completes.

---

## 5. Reference Extraction Design (`tree-sitter-java:0.23.5`)

Empirically verified CST node types from `tree-sitter-java:0.23.5` (matching Quill's pinned grammar):

| Java Construct | Verified CST Node Type(s) | Extracted Fields |
|---|---|---|
| Package | `package_declaration` -> `identifier` / `scoped_identifier` | `packageName` |
| Import | `import_declaration` (`"static"` child, `scoped_identifier`, optional `asterisk`) | `importedName`, `isStatic`, `isWildcard` |
| Inheritance | `superclass` -> `type_identifier` / `generic_type` / `scoped_type_identifier`; `super_interfaces` -> `type_list` | `candidateTargetName`, `EXTENDS` / `IMPLEMENTS` |
| Annotations | `annotation`, `marker_annotation` (`name` field) | `candidateTargetName`, `ANNOTATION` |
| Throws | `throws` -> type nodes | `candidateTargetName`, `THROWS` |
| Field / Param / Return / Type Args | `field_declaration`, `formal_parameter`, `method_declaration`, `type_arguments`, `type_bound` | Constituent type identifiers (`TYPE_REF`), excluding in-scope generic type parameters |
| Constructor Call | `object_creation_expression` (`type`, `arguments`), `explicit_constructor_invocation` (`super` / `this`, `arguments`) | `candidateTargetName`, `arity`, `CONSTRUCTOR_CALL` |
| Method Call | `method_invocation` (optional `object`, `name`, `arguments`) | `qualifierName` (receiver), `candidateTargetName` (method name), `arity`, `CALL` |
| Field Access | `field_access` (`object`, `field`) | `qualifierName`, `candidateTargetName`, `FIELD_ACCESS` |
| Method Reference | `method_reference` (`object`/type + `identifier`) | `qualifierName`, `candidateTargetName`, `METHOD_REF` |

Every extracted `ReferenceCandidate` records:
- `sourceFilePath`, `enclosingSymbolKey` (nullable for file-level imports)
- `referenceKind`, `candidateTargetName`, `qualifierName`, `arity`
- `startLine`, `endLine`, `startByte`, `endByte` (using Quill's existing 1-based line / UTF-8 byte-offset convention from Phase 2C.2)

---

## 6. Resolution Status Model & Deterministic Algorithm

### 6.1 Explicit Resolution Statuses

- **`RESOLVED`**: Uniquely matched to a single `symbols.id` within the same `repository_version_id` (excluding self-loops for `dependency_edges`).
- **`AMBIGUOUS`**: Matched 2 or more candidate `symbols.id` records (e.g., overloaded methods with same arity where parameter types are unknown, or conflicting wildcard imports) — `candidate_symbol_ids` is recorded, and **no `dependency_edges` row is emitted** (fail-closed over false edges).
- **`EXTERNAL`**: Target type/package is not in the repository symbol index and matches a known external namespace (e.g., `java.*`, `javax.*`, `jakarta.*`, `org.springframework.*`, `org.junit.*`, `lombok.*`, `org.slf4j.*`, or an explicit import whose package has zero repository types while non-empty repository packages exist). Recorded with `external_fqn`.
- **`UNRESOLVED`**: Target could not be matched to an internal symbol and is not classified as external (e.g., local variable receiver `x.foo()`, chained call `a.b().c()`, missing file/type).
- **`UNSUPPORTED`**: Syntactic construct intentionally deferred in Stage 1 (e.g., complex lambda target typing, reflection `Class.forName`, dynamic proxy).

### 6.2 Deterministic Resolution Precedence (Java Language Rules)

For **Type References** (given simple or qualified type name `T` in file `F` with package `P`):
1. **Primitive / void / local type parameter check:** Ignore primitives (`int`, `boolean`, etc.) and type parameters declared on enclosing method/class (`T`, `E`, `K`, `V`).
2. **Qualified name (`a.b.C`):** Look up exact `qualified_name = "a.b.C"` in `VersionSymbolIndex`. If not found and prefix matches external namespace -> `EXTERNAL`.
3. **Nested type in enclosing class hierarchy:** Check `enclosingClass.qualifiedName + "." + T`.
4. **Explicit single-type import:** Check `import X.Y.T;` -> look up `X.Y.T` in index (or mark `EXTERNAL` if external).
5. **Same-package type:** Look up `P + "." + T` in index.
6. **Wildcard imports (`import pkg.*;`):** Collect all matching types `pkg + "." + T` across wildcard imports. If 1 match -> `RESOLVED`; if >1 -> `AMBIGUOUS`; if 0 -> check `java.lang.T` (`EXTERNAL`), else `UNRESOLVED`.

For **Method / Field References** (given receiver `Q`, member `M`, arity `k`):
1. **Unqualified `M(k)` or `this.M(k)`:** Search enclosing class, then walk resolved `EXTENDS` ancestors within the repo. Match by `(name = M, arity = k)` (for methods) or `name = M` (for fields). If 1 match -> `RESOLVED`; if >1 (overloads with same arity) -> `AMBIGUOUS`.
2. **Qualified `Q.M(k)`:**
   - If `Q` resolves as a **type name** (static call/access) -> search `Q`'s static/type members.
   - If `Q` matches a **declared field or formal parameter** of the enclosing class/method whose type `T_Q` resolved to an internal symbol -> search `T_Q` (and its resolved `EXTENDS` ancestors) for `(M, k)`.
   - If `Q` is `super` -> search enclosing class's resolved `EXTENDS` parent.
   - Otherwise (e.g., local variable, chained call `a.b().c()`) -> `UNRESOLVED` (or `EXTERNAL` if `T_Q` is `EXTERNAL`).

### 6.3 Deterministic Confidence & Weight Mapping

Rather than arbitrary magic numbers, `dependency_edges.confidence` is mapped deterministically from `resolution_method`:

| `resolution_method` | `confidence` | `provenance` |
|---|---|---|
| `SCIP_EXACT` (future Stage 2) | `1.00` | `SCIP` |
| `FQN_EXACT` / `EXPLICIT_IMPORT` / `SAME_PACKAGE` / `ENCLOSING_TYPE` | `0.95` | `TREE_SITTER` |
| `CONSTRUCTOR_ARITY_UNIQUE` / `MEMBER_ARITY_UNIQUE` | `0.85` | `TREE_SITTER` |
| `WILDCARD_IMPORT_UNIQUE` / `INHERITED_MEMBER_UNIQUE` | `0.75` | `TREE_SITTER` |

---

## 7. External Dependency Strategy

- **Never fabricate `symbols` rows** for JDK (`java.*`, `javax.*`), Spring, JUnit, or Maven dependencies. `symbols` strictly represents repository-owned declarations.
- **Explicit `EXTERNAL` classification:** References to external types/methods are stored in `symbol_references` with `resolution_status = 'EXTERNAL'` and `external_fqn` (e.g., `org.springframework.stereotype.Service`).
- **Value for Quill:** Even without internal graph edges, recording `external_fqn` lets future review checks answer *"Which files depend on `java.sql.*` or `org.springframework.security.*`?"* without polluting the blast-radius graph.

---

## 8. Versioning, Incremental Re-Indexing & Invalidation Model

### 8.1 Version Isolation

All `symbol_references` and `dependency_edges` are scoped by `repository_version_id` with composite foreign keys (`(id, repository_version_id)`). Cross-version edges are structurally impossible.

### 8.2 Cross-File Invalidation Subtlety

Consider `PaymentService.java` (unchanged) calling `PaymentRepository.process(PaymentRequest)`:
- Suppose a PR modifies `PaymentRepository.java` (e.g., deletes `process`, adds an overload `process(PaymentRequest, boolean)`, or renames it).
- `PaymentService.java`'s `content_hash` did **not** change, so file-level incremental parsing might skip re-parsing `PaymentService.java`.
- **What happens in the database:** When `PaymentRepository`'s old symbols are deleted/replaced, `ON DELETE CASCADE` on `dependency_edges.target_symbol_id` automatically deletes stale `PaymentService -> PaymentRepository` edges, and `ON DELETE SET NULL` on `symbol_references.target_symbol_id` clears the stale target pointer.
- **Required Resolver Rule:** Resolution **cannot** be purely file-local! Whenever any symbol in `repository_version_id` is inserted, updated, or deleted:
  1. Re-run **resolution** (not necessarily Tree-sitter parsing) for all `symbol_references` whose `target_symbol_id IS NULL` (including `UNRESOLVED`, `AMBIGUOUS`, and invalidated rows) or whose `candidate_target_name` / `package` overlaps the changed types.
  2. Recompute `dependency_edges` for the affected `source_symbol_id`s from their current `RESOLVED` `symbol_references`.

This keeps unchanged files' AST parsing incremental while guaranteeing **graph consistency** across cross-file edits.

---

## 9. Evidence & Provenance Design

Every `dependency_edges` row is backed by 1 or more `symbol_references` rows sharing `(repository_version_id, source_symbol_id, target_symbol_id)` and mapped `edge_type`. When Quill's future review engine reports *"Modifying `PaymentRepository.process` impacts `PaymentService.process`"*, it can query `symbol_references` to cite:
- Exact `source_file_id` (and file path)
- Exact `start_line`, `end_line`, `start_byte`, `end_byte`
- `resolution_method` (`EXPLICIT_IMPORT`, `MEMBER_ARITY_UNIQUE`, etc.) and `provenance` (`TREE_SITTER` vs `SCIP`).

---

## 10. Technology Evaluation (Staged Strategy)

| Approach | Accuracy | Build / Sandboxing Cost | External Classpath | Fit for Quill |
|---|---|---|---|---|
| **Stage 1: Tree-sitter + Deterministic Repo Symbol Resolver (Recommended Now)** | High for types, imports, inheritance, fields, unique calls; honest `AMBIGUOUS`/`UNRESOLVED` for complex expressions | **Zero build execution**, fast, deterministic, runs in-process on raw source bytes | External types marked `EXTERNAL` | **Best immediate fit** — works on partial/uncompilable PR snapshots without running untrusted Maven/Gradle builds |
| **Stage 2: SCIP Java (`scip-java`) / `javac` (Future Optional Upgrade)** | Compiler-grade overload, lambda, `var`, and chained-call resolution | Requires full Maven/Gradle build + JDK + dependency download + isolated build sandbox | Full JAR symbol resolution | **Deferred to Phase 2E.5+** as an enrichment pass writing `SCIP` provenance rows into the same `symbol_references` + `dependency_edges` tables |

Quill's `reference/scip-java/` audit (Phase 0.5) already confirmed `scip-java` (Apache-2.0) requires a working build environment; running arbitrary PR `pom.xml`/`build.gradle` scripts in the standard worker is a security and reliability boundary that should be isolated separately.

---

## 11. Performance & Memory Considerations

- **Single-pass CST extraction:** Extract references in the same `TSParser` / `TSTree` lifecycle as Phase 2C/2D (or a fast bounded batch pass), avoiding double-parsing files from disk.
- **In-memory `VersionSymbolIndex`:** A 10,000-file Java repo has ~50,000–150,000 symbols. Projecting only `(symbolId, symbolKey, qualifiedName, name, symbolKind, arity, returnType, extendsTypes)` into compact immutable maps takes ~20–40 MB RAM — easily bounded per job.
- **Batch JDBC persistence:** Use `JdbcTemplate.batchUpdate` (matching `WorkerSymbolPersistenceRepository`) to insert `symbol_references` and `dependency_edges` in chunks (e.g., 500 rows/batch).
- **Cycle protection:** During `EXTENDS` ancestor walks in the resolver, track visited `symbolId` sets to prevent infinite loops on malformed/cyclic inheritance declarations.

---

## 12. Proposed Implementation Milestones

| Milestone | Scope | Primary Module(s) |
|---|---|---|
| **Phase 2E.1** | Reference candidate extraction (`ExtractedFileReferences`, `ReferenceCandidate`, `ImportDirective`) using verified `tree-sitter-java:0.23.5` CST nodes + unit tests | `engines/code-indexer` |
| **Phase 2E.2** | Pure-Java deterministic cross-file resolver (`VersionSymbolIndex`, `ImportScope`, `DeterministicDependencyResolver`, `ResolutionStatus`) + unit tests covering A–D & ambiguity | `engines/dependency-graph` |
| **Phase 2E.3** | `V7` Flyway migration (`symbol_references` table + indexes), JDBC persistence repositories, and worker orchestration integration + Testcontainers tests | `apps/backend`, `apps/workers` |
| **Phase 2E.4** | Incremental cross-file invalidation & `BlastRadiusAnalyzer` PostgreSQL recursive CTE implementation + end-to-end PR blast-radius tests | `engines/dependency-graph`, `apps/workers` |
| **Phase 2E.5+ (Future)** | Optional sandboxed `scip-java` enrichment pass upgrading `UNRESOLVED`/`AMBIGUOUS` references to `SCIP` provenance | `engines/code-indexer`, `apps/workers` |

---

## 13. Testing Strategy

- **CST Extraction Tests (`engines/code-indexer`):** Fixture-based unit tests verifying exact extraction of packages, explicit/wildcard/static imports, `extends`/`implements`, annotations, `throws`, field/param/return/generic types, `new`, method calls, field accesses, and method references with exact byte/line spans.
- **Resolver Unit Tests (`engines/dependency-graph`):** Pure in-memory tests covering same-package resolution, explicit vs wildcard import precedence, wildcard collision (`AMBIGUOUS`), nested class lookup, inherited method lookup, overloaded method arity disambiguation vs `AMBIGUOUS`, cyclic `extends` protection, and `EXTERNAL` classification.
- **Database & Integration Tests (`apps/workers` + Testcontainers PostgreSQL 17):**
  - Composite FK isolation across two `repository_version_id`s.
  - `ON DELETE CASCADE` on `dependency_edges` and `ON DELETE SET NULL` on `symbol_references` when a target file is updated/deleted.
  - Unchanged caller file re-resolution when callee file changes.
  - Re-indexing idempotency (no duplicate edges or stale references).

---

## 14. Known Limitations (Stage 1)

1. Local variable type inference (`var x = ...` or local variable declarations inside method bodies) and chained calls (`a.b().c()`) are not type-resolved in Stage 1 and are honestly recorded as `UNRESOLVED`.
2. Overloaded methods with the same arity (e.g., `save(User)` vs `save(Order)`) cannot be disambiguated without argument type inference and are recorded as `AMBIGUOUS`.
3. Implicit `java.lang.*` types are classified as `EXTERNAL` unless shadowed by an explicit same-package/imported repo type.
4. Reflection, Spring `@Autowired` / bean-name wiring, and AOP proxies are not represented as static call edges in Stage 1.

---

## 15. Explicit Decisions & Unresolved Questions

### Decisions Made
- PostgreSQL remains the unified graph + evidence store (no Neo4j).
- `dependency_edges` stores only `RESOLVED` internal edges; `symbol_references` (proposed `V7`) stores all reference sites including `UNRESOLVED`, `AMBIGUOUS`, `EXTERNAL`, and `UNSUPPORTED`.
- Stage 1 uses Tree-sitter + deterministic symbol index resolution; SCIP/compiler resolution is deferred to an optional Stage 2 enrichment pass.

### Unresolved Questions for Human Review
1. **File-level `IMPORTS` edge attribution:** Should `import a.b.C;` emit a `dependency_edges` `IMPORTS` edge from every top-level type in the file to `C`, only from the primary public type, or remain in `symbol_references` without duplicating `DEPENDS_ON` edges?
2. **Test (`TESTS`) edge heuristic:** Should Phase 2E.3/2E.4 derive `TESTS` edges automatically when a `TEST_SOURCE` file references a `PRODUCTION_SOURCE` symbol, or keep `TESTS` edges for Phase 3 test-impact mapping?
3. **`symbol_references` retention:** Should `symbol_references` be retained for all historical `repository_versions`, or pruned for superseded intermediate PR commits on the same retention schedule as `symbols`?
