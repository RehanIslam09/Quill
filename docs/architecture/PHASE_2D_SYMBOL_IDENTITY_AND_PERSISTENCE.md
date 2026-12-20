# Phase 2D — Semantic Symbol Identity & Persistence

## 1. Overview & Architecture Decisions

Phase 2D bridges syntactic AST extraction (Phase 2C) and PostgreSQL persistent code intelligence (`symbols`), establishing deterministic versioned symbol identities, transactional chunk persistence, and live worker activation in `AnalyzePrPlaceholderHandler`.

- **Engine Layer (`engines/code-indexer`, Spring-free)**: `SemanticSymbol`, `JavaSymbolIdentityGenerator`, and `AstToSemanticSymbolMapper`.
- **Database Schema (`apps/backend`, Flyway V6)**: [V6__semantic_symbol_identity_and_metadata.sql](file:///C:/Users/rehan/Quill/apps/backend/src/main/resources/db/migration/V6__semantic_symbol_identity_and_metadata.sql).
- **Worker Persistence & Activation (`apps/workers`)**: `WorkerSymbolPersistenceRepository`, `PersistingJavaAstChunkConsumer`, and `AnalyzePrPlaceholderHandler`.

---

## 2. Symbol Identity Scheme (`quill-java-sym-v1`)

Implemented in [JavaSymbolIdentityGenerator.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/symbol/JavaSymbolIdentityGenerator.java):

| Declaration Kind | Format | Concrete Example |
|---|---|---|
| `CLASS` / `INTERFACE` / `ENUM` / `RECORD` / `ANNOTATION` | `java:v1:<KIND>:<syntacticQualifiedName>` | `java:v1:CLASS:com.example.PaymentService`, `java:v1:ANNOTATION:com.example.Audited` |
| Nested Type | `java:v1:<KIND>:<outerQualifiedName>.<Inner>` | `java:v1:INTERFACE:com.example.PaymentService.Callback` |
| `FIELD` | `java:v1:FIELD:<ownerQualifiedName>#<name>` | `java:v1:FIELD:com.example.PaymentService#status` |
| `CONSTRUCTOR` | `java:v1:CONSTRUCTOR:<ownerQualifiedName>#<init>(<normParamTypes>)` | `java:v1:CONSTRUCTOR:com.example.PaymentService#<init>(PaymentRepository)` |
| `METHOD` | `java:v1:METHOD:<ownerQualifiedName>#<name>(<normParamTypes>)` | `java:v1:METHOD:com.example.PaymentService#process(String)` vs `...#process(Long)` |

### Identity vs. Version vs. Source Location
1. **Symbol Identity (`symbol_key`, `identity_version = 'quill-java-sym-v1'`)**: Line-number-independent, formatting-independent, declaration-order-independent conceptual identity derived from syntactic qualified name, declaration kind, and normalized parameter type list.
2. **Symbol Version (`symbols.id`, `symbols.repository_version_id`)**: Scoped to a specific repository commit snapshot via `UNIQUE (repository_version_id, symbol_key)`.
3. **Source Location (`file_id`, `start_line`, `end_line`, `start_byte`, `end_byte`)**: Updated in place on `ON CONFLICT (repository_version_id, symbol_key) DO UPDATE` while preserving `symbols.id`.

*Renames and Moves*: Renaming or moving a declaration produces a new `symbol_key`; cross-version rename tracking is out of scope for Phase 2D.
*Syntax-Only Type Limitation*: Parameter and return types are syntactically normalized source text (e.g. `String`, `List<R>`), not compiler-resolved FQNs (deferred to Phase 2E / SCIP).

---

## 3. Database Schema Changes (`V6`)

[V6__semantic_symbol_identity_and_metadata.sql](file:///C:/Users/rehan/Quill/apps/backend/src/main/resources/db/migration/V6__semantic_symbol_identity_and_metadata.sql) extends `V2` `symbols` without modifying historical migrations:
- Adds `'ANNOTATION'` to `symbols_kind_check`.
- Adds `symbol_key TEXT NOT NULL`, `identity_version VARCHAR(32) NOT NULL`, `canonical_signature TEXT`, `modifiers TEXT[]`, `annotations TEXT[]`, `type_parameters TEXT[]`, `return_type TEXT`, `extends_types TEXT[]`, `implements_types TEXT[]`, `throws_types TEXT[]`, `start_byte INTEGER`, `end_byte INTEGER`, and `extraction_status VARCHAR(32) CHECK (extraction_status IN ('PARSED', 'PARSED_WITH_ERRORS'))`.
- Adds `CONSTRAINT uq_symbols_version_key UNIQUE (repository_version_id, symbol_key)` and `CREATE INDEX idx_symbols_file_id ON symbols (file_id)`.

---

## 4. Persistence Architecture, Transactions & Referential Integrity

- **AST Mapping ([AstToSemanticSymbolMapper.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/symbol/AstToSemanticSymbolMapper.java))**: Skips `FAILED` and `SKIPPED_RESOURCE_LIMIT` files, preserves `PARSED` and `PARSED_WITH_ERRORS` declarations in parent-before-child order, and deduplicates per-file `symbol_key` conflicts.
- **Chunked JDBC Persistence ([WorkerSymbolPersistenceRepository.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/persistence/WorkerSymbolPersistenceRepository.java))**:
  - Runs `@Transactional` per chunk (never holding a DB transaction open during Tree-sitter parsing).
  - Resolves existing `symbol_key -> id` for `repository_version_id` so unchanged `symbol_key`s retain their `symbols.id`.
  - Upserts in topological waves (roots before children) so `fk_symbols_parent_version` is always satisfied.
  - Deletes stale symbols per processed `file_id` (`DELETE FROM symbols WHERE repository_version_id = ? AND file_id = ? AND NOT (symbol_key = ANY(?))`) and clears symbols for `FAILED`/`SKIPPED_*` files.
- **Referential Integrity**: `dependency_edges` cascades on symbol deletion (`ON DELETE CASCADE`); `code_chunks.symbol_id`, `review_findings.symbol_id`, and `finding_evidence.symbol_id` set `symbol_id = NULL` (`ON DELETE SET NULL`), preserving retained findings and evidence.

---

## 5. Worker Activation & Observability

- [PersistingJavaAstChunkConsumer.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/symbol/PersistingJavaAstChunkConsumer.java) implements `JavaAstChunkConsumer` and emits Micrometer metrics (`quill.symbol.extracted`, `quill.symbol.persisted`, `quill.symbol.persistence.duration`, `quill.symbol.mapping.failures`, `quill.symbol.identity.conflicts`) with no unbounded labels.
- [AnalyzePrPlaceholderHandler.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/execution/AnalyzePrPlaceholderHandler.java) now executes `JavaAstExtractionService.extract(..., symbolPersistingConsumer)` while holding `PrWorkspaceLease` right after `FileDiscoveryService.discoverAndPersist(...)`.

---

## 6. Test Coverage, Benchmark & Validation

- **Unit & Integration Tests Added**:
  - [JavaSymbolIdentityAndMappingTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/symbol/JavaSymbolIdentityAndMappingTest.java)
  - [WorkerSymbolPersistenceIT.java](file:///C:/Users/rehan/Quill/apps/workers/src/test/java/dev/quill/workers/symbol/WorkerSymbolPersistenceIT.java) (Testcontainers PostgreSQL 17: idempotency, 3-level nested parent FKs, `ANNOTATION` kind, `review_findings.symbol_id` preservation & `ON DELETE SET NULL`, stale/failed cleanup)
- **Synthetic 5,000-Symbol Benchmark** (`SymbolBenchmark.java`, 500 Java files x 10 declarations):
  - Parse: `243 ms`, Identity Mapping: `31 ms`, Total: `274 ms`
- **Full 7-Module Validation (`.\mvnw.cmd clean verify -T 1C`)**:
  - **Build Status**: `BUILD SUCCESS` (`51.363 s` wall clock)
  - **Total Tests**: **74 passed**, **0 failures**, **0 errors**, **0 skipped** (`quill-code-indexer`: 33, `quill-dependency-graph`: 3, `quill-hybrid-retrieval`: 2, `quill-review-engine`: 2, `quill-backend`: 22, `quill-workers`: 12 [3 unit + 9 IT])
  - **Checkstyle Violations**: **0** across all 7 modules

---

## 7. Known Limitations & Deferred Work

- `module-info.java` (`MODULE`), sealed `permits` clauses, and record header components remain deferred from AST extraction.
- Cross-file type resolution, import resolution, method call graphs, `dependency_edges` generation, and SCIP Java integration are deferred to **Phase 2E**.
