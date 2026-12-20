# Phase 2C Architecture & Implementation Plan: Java AST Parsing

> **Status:** Revised Architecture Plan (NO CODE CHANGES — Pending Approval)  
> **Target Module:** `engines/code-indexer` (core parsing) + `apps/workers` (orchestration service & Phase 2D handoff)  
> **Scope Boundary:** Syntactic Java AST/CST parsing and deterministic structural extraction only. Semantic symbol identity/DB persistence (**Phase 2D**) and cross-file dependency/reference resolution (**Phase 2E**) are explicitly out of scope.

---

## 1. Executive Summary

Phase 2C equips Quill's `engines/code-indexer` module with deterministic, error-tolerant syntactic parsing of Java source files discovered in Phase 2B.

Key architectural decisions (revised after architecture review):

1. **Aligned Dependencies**: Use **`io.github.bonede:tree-sitter-java:0.23.5` (MIT)** with its declared transitive runtime **`io.github.bonede:tree-sitter:0.26.3` (MIT)** (*tree-sitter-ng*), avoiding unverified minor-version runtime overrides (`0.26.6`), behind a parser-agnostic `JavaAstParser` interface in `engines/code-indexer`.
2. **Simple, Safe Parser Lifecycle**: Use **per-file `try-with-resources`** for both `TSParser` and `TSTree` (no `ThreadLocal` parser pooling in Phase 2C), eliminating stale-state bugs and shutdown leaks.
3. **Unambiguous Coordinates & Strict UTF-8**: `SourceSpan` uses 0-based end-exclusive byte offsets relative to the **original file bytes** (adjusting `+3` if a UTF-8 BOM is stripped), 1-based lines, and 0-based UTF-8 byte columns. Non-UTF-8 / malformed encodings fail explicitly as `ParseStatus.FAILED`.
4. **No Wasted Live-Pipeline Work**: Implement and integration-test `JavaAstExtractionService` in `apps/workers` with `PrWorkspaceLease`, bounded concurrency, cancellation, and error isolation, while keeping live `AnalyzePrPlaceholderHandler` invocation disabled until **Phase 2D** provides a persistent consumer.

---

## 2. Existing Architecture Assessment

Inspection of the current repository confirms the following integration points:

- **Maven & Java Baseline ([pom.xml](file:///C:/Users/rehan/Quill/pom.xml))**:
  - `java.version=21`, `maven.compiler.release=21`, Spring Boot `4.0.10`, JGit `7.8.0.202609011348-r`.
  - Checkstyle (`config/checkstyle/checkstyle.xml`) enforces 120-character line limits, no wildcard imports, and strict formatting across all 7 modules.
- **Code Indexer Engine ([engines/code-indexer/pom.xml](file:///C:/Users/rehan/Quill/engines/code-indexer/pom.xml))**:
  - Plain Java library module (depends only on `org.eclipse.jgit`).
  - Contains `dev.quill.engine.indexer.discovery` (`RepositoryFileScanner`, `DiscoveredFile`, `RepositoryInventory`, `FileLanguage.JAVA`, `IndexabilityStatus.INDEXABLE`) and `dev.quill.engine.indexer.model` (`IndexedSymbol`, `SymbolKind`).
- **Worker Execution & Lease Lifecycle ([AnalyzePrPlaceholderHandler.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/execution/AnalyzePrPlaceholderHandler.java), [WorkerJobExecutor.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/execution/WorkerJobExecutor.java))**:
  - `WorkerJobExecutor` claims a durable `analysis_jobs` row and renews the lease every `leaseDuration / 3` seconds via a heartbeat scheduler.
  - `AnalyzePrPlaceholderHandler.execute(job)` acquires `PrWorkspaceLease`, runs `@Transactional FileDiscoveryService.discoverAndPersist(job.id(), lease)`, and returns `FileDiscoveryResult(repositoryId, repositoryVersionId, commitSha, inventory)` while holding the workspace lock.
- **Database Schema ([V2__repository_snapshots_and_code_intelligence.sql](file:///C:/Users/rehan/Quill/apps/backend/src/main/resources/db/migration/V2__repository_snapshots_and_code_intelligence.sql))**:
  - `files` and `repository_versions` are populated in Phase 2B. `symbols` exists in V2 and will be populated in **Phase 2D**, not Phase 2C.

---

## 3. Dependency, ABI, and Technology Evaluation

### Candidate Comparison

| Criterion | `io.github.bonede:tree-sitter-java` (`0.23.5`) + `tree-sitter` (`0.26.3`) | `io.github.tree-sitter:jtreesitter` (`0.27.0`, official) | `com.github.javaparser:javaparser-core` (`3.29.0`) |
|---|---|---|---|
| **Java Version** | **Java 8+** (works on Java 21 LTS) | **JDK 23+** (requires FFM / JEP 454) | Java 8+ (works on Java 21 LTS) |
| **License** | **MIT** | MIT | Apache-2.0 / LGPL-3.0 dual |
| **Native Packaging** | **Bundled Zig-cross-compiled binaries** (`x86_64-windows`, `x86_64-linux`, `aarch64-linux`, `x86_64-macos`, `aarch64-macos`) | Requires separately compiled native `tree-sitter` + `tree-sitter-java` shared libraries | Pure Java (no native libs) |
| **Error Recovery** | **Full Tree-sitter CST** (`ERROR` / `MISSING` nodes) | Full Tree-sitter CST | Partial recovery |
| **Multi-Language Path** | **Direct** (TS/Python/Go use same API) | Direct | Java-only |

### Dependency & ABI Compatibility Analysis

1. **Expected Maven Dependency Tree**:
   ```text
   dev.quill:quill-code-indexer
   └── io.github.bonede:tree-sitter-java:0.23.5 (compile)
       └── io.github.bonede:tree-sitter:0.26.3 (compile, transitive)
   ```
   - `tree-sitter-java:0.23.5` is the grammar artifact version and explicitly declares `io.github.bonede:tree-sitter:0.26.3` as its runtime dependency.
   - Overriding `tree-sitter` to `0.26.6` without verifying the generated grammar's C-ABI compatibility risks `UnsatisfiedLinkError` or struct layout mismatches if ABI changes occurred between `0.26.3` and `0.26.6`. Therefore, Phase 2C adopts the **aligned pair (`tree-sitter-java:0.23.5` + `tree-sitter:0.26.3`)** as the baseline.
2. **Platform & Native Binary Verification**:
   - `io.github.bonede` packages Zig-cross-compiled shared libraries for `x86_64-windows`, `x86_64-linux`, `aarch64-linux` (Linux ARM64), `x86_64-macos`, and `aarch64-macos`.
   - **Verification Rule**: Actual native loading on Windows x64, Linux x64, and Linux ARM64 (if targeted in CI/Docker) must be proven by the Milestone 2C.1 smoke test rather than assumed from artifact metadata.
   - **Docker Requirement**: Standard glibc-based JRE-21 images (`eclipse-temurin:21-jre`) are required; Alpine (`musl`) is not assumed compatible.

### Milestone 2C.1 Smoke Test Requirements
Before proceeding to Milestone 2C.2, the smoke test must prove:
1. Native runtime loads without `UnsatisfiedLinkError`.
2. `new TreeSitterJava()` instantiates cleanly and is assigned via `parser.setLanguage(lang)`.
3. A real Java source file is parsed into a non-null `TSTree`.
4. The CST root and child declarations are traversed.
5. `TSTree` and `TSParser` native resources are released cleanly via `try-with-resources`.
6. The smoke test passes on Windows x64 (local) and Linux x64 (CI/container).

---

## 4. Parser Lifecycle & Ownership Strategy

To avoid any contradiction between `ThreadLocal` reuse and `try-with-resources` cleanup, Phase 2C uses **one explicit lifecycle: per-file `try-with-resources` ownership** (no `ThreadLocal` pooling in MVP).

- **API Verification**: In `io.github.bonede:tree-sitter`, both `TSParser` and `TSTree` implement `AutoCloseable` (with `Cleaner` as a GC fallback, and deterministic `close()` as primary cleanup). `TSParser` and `TSTree` do **not** have identical lifecycles: `TSParser` is mutable parse state (not thread-safe), whereas `TSTree` is an immutable snapshot of one parse result.
- **Language Instance**: `TreeSitterJava` is stateless/immutable after construction and can be instantiated once per `TreeSitterJavaAstParser` instance.
- **Per-File Parse Execution**:
  ```java
  try (TSParser parser = new TSParser()) {
      parser.setLanguage(javaLanguage);
      try (TSTree tree = parser.parseBytes(null, utf8BytesWithoutBom, TSInputEncoding.TSInputEncodingUTF8)) {
          // Traverse CST synchronously with deadline/depth checks
      }
  }
  ```
- **Error & Cancellation Cleanup**: Whether parsing succeeds, returns `null` (timeout/cancellation), or throws during Java traversal, `TSTree` (if non-null) and `TSParser` are immediately closed in reverse order before returning.
- **Executor Shutdown**: Because no `TSParser` is retained in `ThreadLocal`s or static pools, worker `ExecutorService.shutdownNow()` + `awaitTermination(...)` only waits for active per-file `try-with-resources` blocks to unwind.
- **Future Optimization Path**: If benchmarking shows per-file `TSParser` allocation is a measurable bottleneck (>5% of parse latency), a bounded object pool calling `parser.reset()` between files can be introduced inside `TreeSitterJavaAstParser` without changing any public interface.

---

## 5. Proposed Parser Architecture & Worker Integration Boundary

```mermaid
flowchart LR
    Lease["PrWorkspaceLease<br/>(apps/workers)"] --> Discovery["FileDiscoveryService<br/>(@Transactional DB commit)"]
    Discovery --> Result["FileDiscoveryResult<br/>(INDEXABLE + JAVA files)"]
    Result --> Service["JavaAstExtractionService<br/>(apps/workers, outside DB tx)"]
    Service --> Pool["Bounded Executor<br/>(per-file try-with-resources)"]
    Pool --> Parser["JavaAstParser / TreeSitterJavaAstParser<br/>(engines/code-indexer)"]
    Parser --> HandOff["RepositoryAstResult<br/>(Phase 2D Handoff Contract)"]
```

### Module Ownership & Live Pipeline Boundary
- **`engines/code-indexer`** (`dev.quill.engine.indexer.ast`, `dev.quill.engine.indexer.ast.treesitter`):
  - Zero Spring dependencies; owns `JavaAstParser`, `TreeSitterJavaAstParser`, `RepositoryJavaAstExtractor`, and all immutable AST records.
- **`apps/workers`** (`dev.quill.workers.ast`):
  - Owns `JavaAstExtractionService`, wired via Spring configuration, executing **outside** any `@Transactional` database boundary while holding `PrWorkspaceLease`.
  - **No Wasted Live Work in Phase 2C**: Because AST results are not persisted until **Phase 2D**, `AnalyzePrPlaceholderHandler` will **not** run repository-wide AST parsing on live `ANALYZE_PR` jobs in Phase 2C (or will keep it gated behind `quill.ast.enabled-in-analyze-pr=false` by default) until Phase 2D attaches the `symbols` persistence consumer.
  - `JavaAstExtractionService` and its `RepositoryAstResult` handoff contract are still fully built and verified in `apps/workers` integration tests (`JavaAstExtractionServiceIT`).

---

## 6. AST Extraction Model & Annotation Representation

All models live in `dev.quill.engine.indexer.ast` as immutable Java records:

1. **`JavaDeclarationKind`** (enum):
   - `CLASS`, `INTERFACE`, `ENUM`, `RECORD`, `ANNOTATION`, `METHOD`, `CONSTRUCTOR`, `FIELD`
   - **Annotation Representation**: `@interface` declarations are represented explicitly as `JavaDeclarationKind.ANNOTATION` in Phase 2C. They are **not** coerced to `INTERFACE` in the AST model. Mapping `ANNOTATION` to the V2 `symbols.kind` CHECK constraint (via a V6 migration or explicit mapping) is deferred to **Phase 2D**.
2. **`SourceSpan`**:
   - `int startLine` (1-based inclusive)
   - `int endLine` (1-based inclusive)
   - `int startColumn` (0-based UTF-8 byte column within `startLine`, matching Tree-sitter `TSPoint`)
   - `int endColumn` (0-based UTF-8 byte column within `endLine`)
   - `int startByte` (0-based inclusive byte offset in the **original** file)
   - `int endByte` (0-based exclusive byte offset in the **original** file)
3. **`ParseStatus`** (enum):
   - `PARSED` — Complete syntax tree with zero `ERROR` / `MISSING` nodes
   - `PARSED_WITH_ERRORS` — Recovered CST with `ERROR` or `MISSING` nodes; valid declarations still extracted
   - `SKIPPED_RESOURCE_LIMIT` — Exceeded `maxFileSizeBytes`, native parse timeout, or traversal deadline
   - `FAILED` — I/O error, invalid/unsupported encoding, or unexpected parser failure
4. **`ImportDeclaration`**: `String target`, `boolean isStatic`, `boolean isWildcard`, `SourceSpan span`
5. **`ExtractedField`**: `String name` (one entry per declarator in `private int a, b;`), `String declaredType`, `List<String> modifiers`, `List<String> annotations`, `SourceSpan span`
6. **`ExtractedParameter`**: `String name`, `String declaredType`, `boolean varargs`, `List<String> annotations`
7. **`ExtractedMethod`**: `String name`, `boolean constructor`, `String returnType` (`null` for constructors), `List<String> typeParameters`, `List<ExtractedParameter> parameters`, `List<String> throwsTypes`, `List<String> modifiers`, `List<String> annotations`, `SourceSpan span`
8. **`ExtractedType`**: `JavaDeclarationKind kind`, `String simpleName`, `String syntacticQualifiedName`, `String parentSyntacticQualifiedName`, `List<String> typeParameters`, `List<String> extendsTypes`, `List<String> implementsTypes`, `List<String> modifiers`, `List<String> annotations`, `List<ExtractedField> fields`, `List<ExtractedMethod> methods`, `List<ExtractedType> nestedTypes`, `SourceSpan span`
9. **`ParsedJavaFile`**: `String filePath`, `String contentHash`, `ParseStatus status`, `String packageName`, `List<ImportDeclaration> imports`, `List<ExtractedType> types`, `int syntaxErrorCount`, `String diagnosticSummary`, `ParseProvenance provenance`
10. **`RepositoryAstResult`** (Phase 2D Handoff): `UUID repositoryId`, `UUID repositoryVersionId`, `String commitSha`, `List<ParsedJavaFile> files`, `long durationMs`

---

## 7. Timeout, Resource, and Error-Handling Guarantees

### Distinct Timeout & Limit Layers
1. **File Size Limit (`maxFileSizeBytes`, default `1 MiB`)**: Checked before reading bytes; oversized files return `ParseStatus.SKIPPED_RESOURCE_LIMIT`.
2. **Native Parsing Timeout**: Verify in Milestone 2C.1 whether `tree-sitter:0.26.3` exposes `TSParser.setTimeoutMicros(long)` (or progress/cancellation callback). If exposed, configure it per parse; if native parse returns `null` `TSTree`, return `ParseStatus.SKIPPED_RESOURCE_LIMIT`. Note: **native parse timeout applies only to C-level parsing and does NOT interrupt Java CST visitor traversal.**
3. **CST Traversal Deadline**: `TreeSitterJavaVisitor` checks `System.nanoTime() > traversalDeadlineNanos` at each node visit; if exceeded, aborts traversal cleanly and returns `ParseStatus.SKIPPED_RESOURCE_LIMIT`.
4. **Overall Per-File Deadline**: Combined budget (e.g., `2000 ms` total for native parse + CST traversal) enforced across both phases.
5. **Max Nesting Depth (`maxNestingDepth`, default `64`)**: Guard recursive CST traversal against pathological deeply nested code without `StackOverflowError`; stop descending deeper subtrees and mark `PARSED_WITH_ERRORS` (or `SKIPPED_RESOURCE_LIMIT` if root structure is unusable).
6. **Worker Job Lease Timeout**: `WorkerJobExecutor` renews the job lease every `leaseDuration / 3`s (`300s` default); bounded per-file timeouts prevent any single file from stalling the worker.

### Error Isolation
- One `FAILED`, `PARSED_WITH_ERRORS`, or `SKIPPED_RESOURCE_LIMIT` file **never** aborts sibling files in `RepositoryJavaAstExtractor` or `JavaAstExtractionService`.
- In `PARSED_WITH_ERRORS`, valid declarations whose identifier and span nodes are non-missing are still extracted; malformed nodes with missing identifiers are skipped.

---

## 8. Native Runtime Security Limitations

- **In-Process Native Risk**: Executing a C library (`tree-sitter` + `tree-sitter-java`) inside the worker JVM via JNI means file-size limits, timeouts, and depth caps **reduce exposure** but **cannot guarantee protection against a native `SIGSEGV` or memory corruption** triggered by an adversarial input or native binding bug.
- **MVP Decision**: In-process parsing remains the Phase 2C MVP approach (no separate parsing microservice or sidecar container).
- **Isolation Seam**: Keeping all Tree-sitter calls behind `JavaAstParser` allows future migration to an out-of-process worker/sandbox without changing `apps/workers` orchestration or Phase 2D persistence.

---

## 9. Source-Location & Encoding Strategy

1. **Coordinate System**:
   - **Byte offsets**: `startByte` (0-based inclusive), `endByte` (0-based exclusive), **relative to the original file bytes** (`originalBytes[startByte..endByte]` always slices the exact source text).
   - **Lines**: **1-based** (`TSPoint.row + 1`).
   - **Tree-sitter columns**: **0-based UTF-8 byte columns** (`TSPoint.column`). Display-oriented UTF-16/character columns are not stored in `SourceSpan` and are derived separately if ever needed by UI/GitHub adapters.
2. **UTF-8 Validation & Encoding Errors**:
   - Read raw bytes with `Files.readAllBytes(file)` (checked against `maxFileSizeBytes` and opened with `LinkOption.NOFOLLOW_LINKS`).
   - Reject UTF-16 BOMs (`FE FF`, `FF FE`) and validate UTF-8 strictly using `StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)`.
   - Invalid or unsupported encodings are **never** silently decoded with replacement characters; they return `ParseStatus.FAILED` with a concise encoding diagnostic.
3. **UTF-8 BOM Handling**:
   - If a UTF-8 BOM (`EF BB BF`, 3 bytes) is present, pass the slice `originalBytes[3..len]` to Tree-sitter and **add `+3` to every extracted `startByte` and `endByte`** so offsets remain 100% relative to `originalBytes`.
4. **CRLF vs. LF**:
   - Pass raw bytes without line-ending normalization so byte offsets remain exact on both CRLF and LF files.

---

## 10. Provenance & Determinism Strategy

- Iterate `FileDiscoveryResult.inventory().files()` in deterministic lexicographical `filePath` order; when parsing concurrently across a bounded executor, reassemble `RepositoryAstResult.files()` in the same sorted order.
- Traverse CST children in ascending `startByte` order.
- Attach `ParseProvenance("tree-sitter-ng", "0.26.3", "tree-sitter-java", "0.23.5")` and Phase 2B `contentHash` to every `ParsedJavaFile`.

---

## 11. Testing Strategy & Java Grammar Fixtures

### Unit Tests (`engines/code-indexer`, JUnit 5)
1. **Java 8–21 Grammar Coverage Fixtures**:
   - Simple classes, interfaces + implementations, enums, **records**, **annotation declarations (`@interface`)**, nested/static/inner classes.
   - **Sealed classes and interfaces** (`sealed`, `permits`, `non-sealed`).
   - **Switch expressions**, **text blocks**, **pattern matching** (`instanceof` pattern, switch/record patterns supported by `tree-sitter-java:0.23.5`).
   - **Modules (`module-info.java`)**.
   - **Nested generic types** (`Map<String, List<Optional<T>>>`), generic methods, bounded type parameters, wildcards.
   - Constructors, overloaded methods, varargs, `throws` clauses, modifiers, annotations, multiple declarators (`private int a, b;`), regular and static imports.
   - *Note*: Explicitly separate stable Java 8–21 syntax from preview features; do not claim support for any syntax not empirically verified against `tree-sitter-java:0.23.5`.
2. **Encoding & Coordinate Tests**:
   - UTF-8 BOM (`EF BB BF`) + exact `originalBytes[startByte..endByte]` slicing.
   - Multibyte Unicode identifiers (`class Café { int π = 3; }`).
   - CRLF (`\r\n`) and LF (`\n`) byte-offset accuracy.
   - Malformed UTF-8 / UTF-16 BOM returning `ParseStatus.FAILED`.
3. **Edge Cases, Error Recovery & Limits**:
   - Empty files, comment-only files, declaration-like text inside comments/strings/text blocks.
   - Syntax errors, incomplete/truncated files (`PARSED_WITH_ERRORS`), oversized files, timeout/traversal deadline (`SKIPPED_RESOURCE_LIMIT`), deeply nested trees (`maxNestingDepth`), and repeat-parse determinism.

### Worker Integration Tests (`apps/workers`, Testcontainers PostgreSQL 17 + Redis + JGit)
- Multi-file Java repository extraction via `JavaAstExtractionService` while holding `PrWorkspaceLease`.
- Verify one broken/oversized/invalid-encoding file does not abort sibling files.
- Verify bounded concurrency, cancellation, `RepositoryAstResult` version/commit association, and determinism.

---

## 12. Benchmark Methodology

Execute a local benchmark on a representative multi-file Java repository fixture (realistic 100–500 line Spring/Maven classes, generics, records, annotations, and ~5% syntax-error files):
- Measure total Java files, total source bytes, throughput (`files/sec`, `MB/sec`), latency (`mean`, `p50`, `p95`, `p99`, `max`), heap delta / RSS across 1 vs. 4 bounded threads, and syntax-error overhead.
- Report only observed measurements after Milestone 2C.3/2C.4.

---

## 13. Phased Implementation Roadmap

| Milestone | Objective | Deliverables | Acceptance Criteria |
|---|---|---|---|
| **2C.1: Dependency & Native Smoke Spike** | Add `tree-sitter-java:0.23.5` (bringing `tree-sitter:0.26.3`) to `pom.xml` / `engines/code-indexer/pom.xml` and verify native ABI & lifecycle. | Dependency tree check, `JavaAstParser`, `TreeSitterJavaAstParser` spike, Windows/Linux smoke test. | Smoke test loads native lib, instantiates `TreeSitterJava`, assigns to `TSParser`, parses & traverses a Java file, closes `TSTree`/`TSParser`. |
| **2C.2: AST Model & Java 8–21 Extractor** | Implement immutable `dev.quill.engine.indexer.ast` records (`JavaDeclarationKind.ANNOTATION` distinct) and CST visitor. | `ParsedJavaFile`, `ExtractedType`, `ExtractedMethod`, `ExtractedField`, `SourceSpan`, `TreeSitterJavaVisitor`. | All Java 8–21, BOM, Unicode, CRLF/LF, and byte-slicing unit tests pass. |
| **2C.3: Timeouts, Limits & Error Recovery** | Implement strict UTF-8 validation, `PARSED_WITH_ERRORS`, native timeout + traversal deadline, `maxNestingDepth`, and `RepositoryJavaAstExtractor`. | `JavaParseConfig`, `RepositoryJavaAstExtractor`, error/limit unit tests. | Faulty/deep/oversized/non-UTF-8 files degrade cleanly without aborting sibling files. |
| **2C.4: Worker Orchestration & Phase 2D Handoff** | Implement `JavaAstExtractionService` in `apps/workers` using `PrWorkspaceLease`, bounded concurrency, cancellation, and `RepositoryAstResult` handoff (kept gated off in live `AnalyzePrPlaceholderHandler` until Phase 2D). | `JavaAstExtractionService`, `RepositoryAstResult`, `quill.ast.*` config, `JavaAstExtractionServiceIT`, `PHASE_2C_IMPLEMENTATION.md`. | Full 7-module `.\mvnw.cmd clean verify -T 1C` passes with 0 Checkstyle violations. |

---

## 14. Unresolved Technical Decisions (To Verify in Milestone 2C.1 / Phase 2D)

1. **Exact Timeout API in `tree-sitter:0.26.3`**: Confirm during Milestone 2C.1 whether `TSParser.setTimeoutMicros(long)` or `TSParser` cancellation callback is exposed in `io.github.bonede:tree-sitter:0.26.3`; if absent, rely on the traversal deadline + interruptible executor wrapper.
2. **Linux ARM64 (`aarch64-linux`) Runtime Verification**: Confirm in CI/container testing if Quill targets ARM64 runners in addition to Windows x64 and Linux x64.
3. **Preview Syntax Support in `tree-sitter-java:0.23.5`**: Empirically verify which Java 21 pattern-matching / preview constructs parse cleanly vs. trigger `PARSED_WITH_ERRORS`.
4. **Database Mapping for `ANNOTATION` (`@interface`)**: Decide in **Phase 2D** whether to add `'ANNOTATION'` to `V2` `symbols.kind` via a `V6` migration or map it at persistence time.
