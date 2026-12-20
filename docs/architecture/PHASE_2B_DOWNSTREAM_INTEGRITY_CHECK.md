# Phase 2B — Final Downstream Data Integrity Check

## 1. Objective

Audit how `WorkerFileInventoryRepository.upsertDiscoveredFiles` (and `CodeIntelligenceJdbcRepository.upsertFilesIdempotently`) handles files whose `content_hash` changes during re-indexing of the same `repository_version_id`, ensuring that preserving `files.id` for unchanged files never leaves stale downstream indexing artifacts (`symbols`, `dependency_edges`, `code_chunks`, `code_embeddings`) attached to changed file contents.

---

## 2. Actual SQL & Foreign-Key Behavior Inspected

### Migrations Inspected
- **[V2__repository_snapshots_and_code_intelligence.sql](file:///C:/Users/rehan/Quill/apps/backend/src/main/resources/db/migration/V2__repository_snapshots_and_code_intelligence.sql)**:
  - `files`: `CONSTRAINT uq_files_version_path UNIQUE (repository_version_id, file_path)`, `CONSTRAINT uq_files_id_version UNIQUE (id, repository_version_id)`
  - `symbols`: `CONSTRAINT fk_symbols_file_version FOREIGN KEY (file_id, repository_version_id) REFERENCES files (id, repository_version_id) ON DELETE CASCADE`
  - `dependency_edges`: `fk_dependency_edges_source_version` and `fk_dependency_edges_target_version` reference `symbols (id, repository_version_id)` with `ON DELETE CASCADE`
- **[V3__hybrid_retrieval_and_embeddings.sql](file:///C:/Users/rehan/Quill/apps/backend/src/main/resources/db/migration/V3__hybrid_retrieval_and_embeddings.sql)**:
  - `code_chunks`: `CONSTRAINT fk_code_chunks_file_version FOREIGN KEY (file_id, repository_version_id) REFERENCES files (id, repository_version_id) ON DELETE CASCADE`
  - `code_embeddings`: `CONSTRAINT fk_code_embeddings_chunk_version FOREIGN KEY (chunk_id, repository_version_id) REFERENCES code_chunks (id, repository_version_id) ON DELETE CASCADE`
- **[V5__review_findings_and_evidence.sql](file:///C:/Users/rehan/Quill/apps/backend/src/main/resources/db/migration/V5__review_findings_and_evidence.sql)**:
  - `review_findings.symbol_id` and `finding_evidence.symbol_id` reference `symbols (id, repository_version_id)` with `ON DELETE SET NULL (symbol_id)` (no `RESTRICT` constraint on `files` or `symbols`).

### Original Upsert SQL (Before Fix)
Both `WorkerFileInventoryRepository.upsertDiscoveredFiles` and `CodeIntelligenceJdbcRepository.upsertFilesIdempotently` executed:

```sql
INSERT INTO files (
    id, repository_version_id, file_path, language, content_hash, line_count, is_test
)
VALUES (?, ?, ?, ?, ?, ?, ?)
ON CONFLICT (repository_version_id, file_path) DO UPDATE
SET language = EXCLUDED.language,
    content_hash = EXCLUDED.content_hash,
    line_count = EXCLUDED.line_count,
    is_test = EXCLUDED.is_test
WHERE files.content_hash IS DISTINCT FROM EXCLUDED.content_hash
   OR files.language IS DISTINCT FROM EXCLUDED.language
   OR files.line_count IS DISTINCT FROM EXCLUDED.line_count
   OR files.is_test IS DISTINCT FROM EXCLUDED.is_test
```

---

## 3. Audit Findings

1. **When `content_hash` changed, `files.id` remained unchanged**: `ON CONFLICT DO UPDATE` updated `files.content_hash` in place without changing `files.id`.
2. **Stale downstream artifacts were possible**: Because the `files` row was updated in place rather than deleted, PostgreSQL `ON DELETE CASCADE` never fired. Any existing `symbols`, `dependency_edges`, `code_chunks`, and `code_embeddings` referencing that `files.id` would remain intact in the database with old line spans, old chunk text, and old vectors.
3. **Downstream records were not marked stale**: `symbols` has no `file_content_hash` column, so a subsequent indexing pass could not distinguish `symbols` generated from an old file hash from `symbols` generated from the new hash.
4. **Cascade FKs are properly configured**: Deleting the `files` row cascades cleanly to `symbols` -> `dependency_edges`, `code_chunks` -> `code_embeddings`, and sets `review_findings.symbol_id` / `finding_evidence.symbol_id` to `NULL`.

---

## 4. Correction Made

With zero schema changes, added a pre-upsert batch delete for changed-hash rows in:
- [WorkerFileInventoryRepository.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/persistence/WorkerFileInventoryRepository.java)
- [CodeIntelligenceJdbcRepository.java](file:///C:/Users/rehan/Quill/apps/backend/src/main/java/dev/quill/backend/persistence/jdbc/CodeIntelligenceJdbcRepository.java)

```sql
DELETE FROM files
WHERE repository_version_id = ?
  AND file_path = ?
  AND content_hash IS DISTINCT FROM ?
```

### Resulting Invariant
- **Unchanged `content_hash`**: The `DELETE` matches 0 rows, `files.id` is preserved, and all downstream `symbols`, `dependency_edges`, `code_chunks`, and `code_embeddings` remain intact.
- **Changed `content_hash`**: The `DELETE` removes the old `files` row, PostgreSQL `ON DELETE CASCADE` purges all stale downstream artifacts for that file, and the subsequent `INSERT` creates a fresh `files` row with a new `files.id`.
- **Deleted/excluded files**: The trailing `DELETE FROM files WHERE repository_version_id = ? AND NOT (file_path = ANY(?))` removes stale paths and cascades to their downstream artifacts.

---

## 5. Regression Test & Validation Results

Added a focused regression test in [WorkerExecutionIT.java](file:///C:/Users/rehan/Quill/apps/workers/src/test/java/dev/quill/workers/execution/WorkerExecutionIT.java) (`shouldExecuteAnalyzePrJobWithGitWorkspaceAndIgnoreDuplicateNotifications`) that:
1. Inserts `symbols` and `code_chunks` referencing `Service.java`'s `files.id`.
2. Re-upserts `Service.java` with its unchanged `content_hash` and verifies `files.id`, `symbols`, and `code_chunks` remain intact.
3. Re-upserts `Service.java` with a changed `content_hash` (`"def456"`) and verifies a new `files.id` is assigned and stale `symbols` and `code_chunks` are cascaded away (`count = 0`).

### Maven Validation (`.\mvnw.cmd clean verify -T 1C`)

- **Build Status**: `BUILD SUCCESS` (01:50 min wall clock)
- **Total Tests**: **53 passed**, **0 failures**, **0 errors**, **0 skipped** (`quill-code-indexer`: 17, `quill-dependency-graph`: 3, `quill-hybrid-retrieval`: 2, `quill-review-engine`: 2, `quill-backend`: 22, `quill-workers`: 7)
- **Checkstyle Violations**: **0** across all 7 modules

Ready for human approval before Phase 2C.
