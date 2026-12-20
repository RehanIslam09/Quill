# Phase 2E.3 — Reference Persistence & Worker Integration

> **Status:** Implemented (Unit Tests & Checkstyle Passed; Integration Tests Pending Docker)  
> **Modules:** `apps/backend` (`V7` migration), `engines/code-indexer` (single-pass batch propagation), `apps/workers` (persistence, resolution orchestration, metrics)

---

## 1. Flyway `V7` Schema (`symbol_references`)

Migration: `apps/backend/src/main/resources/db/migration/V7__symbol_references_and_resolution_evidence.sql`.

- Stores every extracted reference candidate regardless of resolution outcome (`RESOLVED`, `UNRESOLVED`, `AMBIGUOUS`, `EXTERNAL`, `UNSUPPORTED`).
- **Composite Foreign Keys & Version Isolation:**
  - `fk_symbol_references_source_file_version (source_file_id, repository_version_id)` -> `files(id, repository_version_id) ON DELETE CASCADE`
  - `fk_symbol_references_source_symbol_version (source_symbol_id, repository_version_id)` -> `symbols(id, repository_version_id) ON DELETE SET NULL (source_symbol_id)`
  - `fk_symbol_references_target_symbol_version (target_symbol_id, repository_version_id)` -> `symbols(id, repository_version_id) ON DELETE SET NULL (target_symbol_id)`
  - `repository_version_id` -> `repository_versions(id) ON DELETE CASCADE`
- **Indexes:**
  - `uq_symbol_references_version_key (repository_version_id, reference_key)`
  - `idx_symbol_references_version_source_file (repository_version_id, source_file_id)`
  - `idx_symbol_references_version_source_symbol (repository_version_id, source_symbol_id)`
  - `idx_symbol_references_version_target_symbol (repository_version_id, target_symbol_id)`
  - `idx_symbol_references_version_status (repository_version_id, resolution_status)`
  - `idx_symbol_references_version_kind (repository_version_id, reference_kind)`

---

## 2. Deterministic `reference_key` Generation

`ReferenceKeyGenerator` computes a 64-character SHA-256 hex digest over:
`repositoryVersionId | sourceFilePath | referenceKind | sourceSymbolKey | candidateTargetName | qualifierName | arity | startByte | endByte | startLine | endLine | occurrenceIndex`.

An in-run `occurrenceIndex` (`0, 1, 2...`) disambiguates multiple candidates sharing identical coordinates within the same file.

---

## 3. Resolution Evidence Persistence & Edge Mapping

`WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges` persists:
- All 5 resolution statuses (`RESOLVED`, `UNRESOLVED`, `AMBIGUOUS` with sorted `candidate_target_symbol_keys`, `EXTERNAL` with `external_fqn`, `UNSUPPORTED` with `diagnostic_code`).
- Deduplicated internal `dependency_edges` **only** when `status == RESOLVED`, `sourceSymbolId != null`, `targetSymbolId != null`, and `!sourceSymbolId.equals(targetSymbolId)`:
  - `CALL`, `CONSTRUCTOR_CALL`, `METHOD_REF` -> `CALLS`
  - `EXTENDS` -> `EXTENDS`
  - `IMPLEMENTS` -> `IMPLEMENTS`
  - `TYPE_REF`, `ANNOTATION`, `THROWS`, `FIELD_ACCESS` -> `DEPENDS_ON`
  - `IMPORT` -> no edge by default (evidence preserved in `symbol_references`)
- Confidence is mapped deterministically from `ResolutionMethod` (`0.95` FQN/explicit/same-pkg/enclosing/static-import, `0.85` constructor/member/receiver-field, `0.75` wildcard/inheritance).

---

## 4. Single-Pass Worker Orchestration Sequence

`AnalyzePrPlaceholderHandler.execute` runs under an active `PrWorkspaceLease`:
1. Acquire `PrWorkspaceLease`.
2. `FileDiscoveryService.discoverAndPersist` (persists `files` inventory).
3. `JavaAstExtractionService.extractWithReferences` (single-pass `TreeSitterJavaAstParser.parseControlledWithReferences` in bounded chunks; persists `symbols` per chunk via `PersistingJavaAstChunkConsumer` and retains only lightweight `ExtractedFileReferences` records, discarding source bytes and `ParsedJavaFile`).
4. `WorkerReferenceResolutionService.resolveAndPersist`:
   - Loads all persisted `SemanticSymbol`s for `repositoryVersionId` via `WorkerSymbolPersistenceRepository.loadVersionSymbols`.
   - Builds `VersionSymbolIndex` once for the complete repository version.
   - Runs `DeterministicReferenceResolver.resolveAll`.
   - Atomically upserts `symbol_references` & `dependency_edges` and deletes stale `symbol_references` / `TREE_SITTER` `dependency_edges` in one `@Transactional` call.

---

## 5. Transaction, Retry, and Idempotency Semantics

- Symbols are persisted chunk-by-chunk; reference resolution and edge persistence execute in a single PostgreSQL transaction **only after** all symbol chunks succeed.
- On retry or crash recovery, `ON CONFLICT (repository_version_id, reference_key) DO UPDATE` and `ON CONFLICT (repository_version_id, source_symbol_id, target_symbol_id, edge_type) DO UPDATE` prevent duplicates, while stale-row deletion removes obsolete references and `TREE_SITTER` edges from the same transaction.

---

## 6. Metrics & Observability

Bounded-cardinality Micrometer metrics in `WorkerReferenceResolutionService` (no repo IDs, file paths, or symbol names in tags):
- `quill.reference.candidates.total`
- `quill.reference.resolved`
- `quill.reference.unresolved`
- `quill.reference.ambiguous`
- `quill.reference.external`
- `quill.reference.unsupported`
- `quill.dependency.edges.persisted`
- `quill.reference.resolution.duration`
- `quill.reference.persistence.duration`

---

## 7. Known Limitations & Deferred Work

- Incremental cross-file invalidation (re-resolving unchanged caller files when a callee file changes) is deferred to Phase 2E.4.
- `BlastRadiusAnalyzer` PostgreSQL recursive CTE integration is deferred to Phase 2E.4.
- `TESTS` edge derivation, local variable / chained-call inference, and optional `scip-java` enrichment remain deferred.
