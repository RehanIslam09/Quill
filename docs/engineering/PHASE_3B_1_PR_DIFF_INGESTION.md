# Phase 3B.1 — PR Diff Ingestion & Immutable Change Set Foundation

**Status:** COMPLETE (`.\mvnw.cmd clean verify -T 1C` BUILD SUCCESS across 7/7 Maven modules, 0 Checkstyle violations, 125 unit tests + 58 integration tests passing)  
**Predecessor:** [PHASE_3B_0_PR_CHANGE_INTELLIGENCE_READINESS.md](file:///C:/Users/rehan/Quill/docs/engineering/PHASE_3B_0_PR_CHANGE_INTELLIGENCE_READINESS.md), [PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md](file:///C:/Users/rehan/Quill/docs/engineering/PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md)  
**Scope Boundary:** Phase 3B.1 stops strictly at deterministic PR diff ingestion and immutable persistence (`pull_request_change_sets`, `pull_request_files`, `pull_request_file_hunks`). Symbol impact mapping, contract diffs, AI findings, Phase 3A REST APIs, and frontend work remain untouched for subsequent phases.

---

## 1. Architecture & Components Delivered

### 1.1 Pure-Java Diff Engine (`engines/code-indexer`)

Package: `dev.quill.engine.indexer.diff`

- **`JGitDiffEngine`**: Computes deterministic three-dot merge-base diffs (`merge_base_sha -> head_sha`) directly on local JGit repositories using `HistogramDiff` (`DiffAlgorithm.SupportedAlgorithm.HISTOGRAM`) and bounded `RenameDetector`.
- **Immutable Models & Policy Types:**
  - `DiffLimits`: Resource and batch bounds (`maxChangedFiles = 500`, `maxTotalDiffBytes = 5_242_880`, `maxBlobBytesForDiff = 1_048_576`, `maxPerFilePatchBytes = 262_144`, `maxHunksPerFile = 200`, `maxLinesPerHunk = 500`, `renameLimit = 1000`, `contextLines = 3`, `maxProcessingDuration = 30s`, `persistenceBatchSize = 200`).
  - `DiffFileChangeType`: `ADDED`, `MODIFIED`, `DELETED`, `RENAMED`, `COPIED`, `TYPE_CHANGED`, `BINARY`, `MODE_CHANGED`, `UNSUPPORTED`.
  - `DiffHunk`, `DiffFileChange`, `ThreeDotDiffResult` (`ALGORITHM_VERSION = "jgit-histogram-v1"`).
  - `DiffComputationException` with `DiffFailureKind` (`INVALID_REVISION`, `REVISION_NOT_FOUND`, `NO_MERGE_BASE`, `CANCELLED`, `CORRUPT_OBJECT`, retryable `TIMEOUT`, retryable `IO_ERROR`).
- **Workspace & Git Adapter Integration:**
  - `GitRepositoryClient.computeThreeDotDiff(...)` / `JGitRepositoryClient.computeThreeDotDiff(...)`
  - `RepositoryWorkspaceManager.AcquiredWorkspace.computeThreeDotDiff(...)`

### 1.2 Database Schema (`V8__pr_change_sets_and_diff_hunks.sql`)

Location: `apps/backend/src/main/resources/db/migration/V8__pr_change_sets_and_diff_hunks.sql`

1. **`pull_request_change_sets`**:
   - Tracks `repository_id`, `pull_request_id`, `pull_request_revision_id`, optional `analysis_job_id` (`ON DELETE SET NULL (analysis_job_id)`), `change_set_key` (`UNIQUE`), `base_sha`, `head_sha`, `merge_base_sha`, `merge_base_count`, `diff_strategy = 'THREE_DOT_MERGE_BASE'`, `algorithm_version`, optional `base_repository_version_id` and `head_repository_version_id`, `status IN ('PENDING', 'COMPLETED', 'PARTIAL', 'FAILED')`, counts, `truncated`, `truncation_reason`, `error_message`, `created_at`, `completed_at`.
   - Enforces cross-repository and cross-PR isolation via composite foreign keys to `pull_requests (id, repository_id)`, `pull_request_revisions (id, pull_request_id)` and `(id, repository_id)`, `analysis_jobs (id, pull_request_revision_id)`, and `repository_versions (id, repository_id)`.
2. **`pull_request_files` (V4 table extended)**:
   - Extends the previously unused V4 `pull_request_files` table with `repository_id`, `change_set_id`, `file_index`, `language`, `old_file_mode`, `new_file_mode`, `old_blob_sha`, `new_blob_sha`, `rename_score`, `is_binary`, `is_unsupported`, `unsupported_reason`, `hunks_truncated`, `patch_bytes`, and the expanded `chk_pr_files_change_type` check constraint.
   - Replaces legacy `uq_pr_files_revision_path` with `uq_pr_files_change_set_path (change_set_id, file_path)`, `uq_pr_files_change_set_order (change_set_id, file_index)`, `uq_pr_files_id_repo (id, repository_id)`, and `uq_pr_files_id_change_set (id, change_set_id)`, bound by composite FKs to both `pull_request_change_sets` and `pull_request_revisions`.
3. **`pull_request_file_hunks`**:
   - Normalized bounded hunk records referencing `(pull_request_file_id, repository_id)`, `(pull_request_file_id, change_set_id)`, and `(change_set_id, repository_id)` with `ON DELETE CASCADE`, uniquely ordered by `(pull_request_file_id, hunk_index)` and keyed by `(pull_request_file_id, hunk_key)`.

### 1.3 Worker Persistence, Fencing & Pipeline Integration (`apps/workers`)

- **`WorkerFileInventoryRepository`**:
  - Added read-only `findVersionId(UUID repositoryId, String commitSha)` so linking `base_repository_version_id` / `head_repository_version_id` never creates or mutates `repository_versions`.
  - Added `assertActiveJobLeaseOnly(VersionFencingContext fencing)` locking `analysis_jobs` with `SELECT ... FOR UPDATE` and verifying `(worker_id, attempt_count, status = 'RUNNING')` plus post-lock `lease_expires_at >= clock_timestamp()` without blocking on immutable `READY` `repository_versions`.
- **`WorkerChangeSetPersistenceRepository`**:
  - Computes deterministic `change_set_key = SHA-256(repositoryId + ":" + revisionId + ":" + mergeBaseSha + ":" + headSha + ":" + algorithmVersion)`.
  - Inside `@Transactional`: executes `assertActiveJobLeaseOnly(fencing)`, checks `cancellationCheck`, acquires `SELECT id FROM pull_request_revisions ... FOR UPDATE`, preserves existing immutable `COMPLETED` (and non-replaced `PARTIAL`) change sets idempotently, deletes `FAILED`/`PENDING` rows before re-inserting, and persists `pull_request_files` and `pull_request_file_hunks` in configurable JDBC batches while checking cancellation between batches.
- **`PullRequestDiffService` & `AnalyzePrPlaceholderHandler`**:
  - Configures `DiffLimits` bean in `WorkspaceConfiguration` via `quill.diff.*` properties.
  - Translates `DiffComputationException`: `CANCELLED -> JobOwnershipLostException`, `TIMEOUT`/`IO_ERROR -> retryable RepositoryIngestionException`, and `INVALID_REVISION`/`REVISION_NOT_FOUND`/`NO_MERGE_BASE`/`CORRUPT_OBJECT -> PermanentJobFailureException`.
  - Fast-skips Git cloning in `AnalyzePrPlaceholderHandler` only when BOTH the `head` `repository_versions` snapshot is reusable AND `hasReusableChangeSet(revisionId)` is true; otherwise acquires `PrWorkspaceLease`, preserves `READY` snapshots untouched, indexes `head` only when needed, and computes/persists the three-dot change set while holding `PrWorkspaceLease`.
  - Emits bounded Micrometer metrics without repository IDs, file paths, or SHAs: `quill.diff.duration`, `quill.diff.rename_detection.duration`, `quill.diff.files.changed`, `quill.diff.patch.bytes`, `quill.diff.hunks.total`, `quill.diff.files.binary`, `quill.diff.changeset.completed`, `quill.diff.changeset.partial`, and `quill.diff.changeset.failed`.

---

## 2. Three-Dot Diff & Safety Guarantees

1. **Strict Three-Dot Semantics (`merge_base(base_sha, head_sha) -> head_sha`)**: Target branch commits arriving after PR branch creation are excluded by resolving merge base(s) via JGit `RevFilter.MERGE_BASE` over verified local commits and diffing against the canonical deterministic merge base (`RevWalk` / sorted SHA selection on criss-cross ancestry, recording `merge_base_count >= 1`).
2. **Explicit Failure Policy**: Never falls back to two-dot `base -> head` when merge bases are absent (`NO_MERGE_BASE` fails permanently); never persists truncated diffs as `COMPLETED` (`truncated = true` always sets `status = 'PARTIAL'`).
3. **Read-Only Immutability Protection**: Computing a PR change set never creates, resets, or downgrades `READY` `repository_versions` (`base_repository_version_id` is looked up read-only; if absent, stored as `NULL`).
4. **Cancellation & Fencing Atomicity**: Mid-batch cancellation throws `JobOwnershipLostException` and rolls back the entire `@Transactional` persistence unit, leaving zero orphaned change sets, files, or hunks.

---

## 3. Verification Results

Executed command after final edits:

```powershell
.\mvnw.cmd clean verify -T 1C
```

- **Build Result:** `BUILD SUCCESS` across all **7/7 Maven modules** (`02:52 min` wall clock), **0 Checkstyle violations**.
- **Unit Tests (Surefire — 125 passed, 0 failures, 0 errors, 0 skipped):**
  - `quill-code-indexer`: 54 tests (including `JGitDiffEngineTest`: 5 tests covering three-dot isolation, core change types, special modes/binary/empty/EOF newline/CRLF/Unicode/symlinks/submodules, resource limits/truncation, criss-cross merge bases, missing/orphan commits, cancellation)
  - `quill-dependency-graph`: 8 tests
  - `quill-hybrid-retrieval`: 2 tests
  - `quill-review-engine`: 2 tests
  - `quill-backend`: 21 tests
  - `quill-workers`: 38 tests (including `AnalyzePrHandlerTest`: 4 tests)
- **Integration Tests (Failsafe against PostgreSQL 17 Testcontainers — 58 passed, 0 failures, 0 errors, 0 skipped):**
  - `quill-backend`: 26 tests (including `SchemaMigrationAndIntegrityIT`: 3 tests validating Flyway V1–V8, composite cross-repo/cross-PR FK enforcement, and cascade deletes)
  - `quill-workers`: 32 tests (including `WorkerChangeSetPersistenceIT`: 3 tests, `AnalyzePrDiffWorkerIT`: 2 tests including 120-file PR pipeline benchmark & 25-file limit `PARTIAL` verification, `RepositoryVersionImmutabilityIT`: 7 tests verifying `READY` immutability + zero-clone reuse on repeat PR analysis)
- **Total:** **183 tests passed, 0 failures, 0 errors, 0 skipped**.
- **Benchmark Observation (`AnalyzePrDiffWorkerIT`):** End-to-end 120-file Java PR ingestion (JGit clone, file discovery, Tree-sitter AST extraction, symbol persistence, three-dot diff computation, and V8 batch persistence) completed as `COMPLETED` inside `AnalyzePrDiffWorkerIT` (full suite wall time `15.28 s`, well below `60 s` threshold).

---

## 4. Known Scope Boundaries & Next Steps (Phase 3B.2)

- Purely diff/file/hunk ingestion is implemented here; mapping hunks cleanly onto `symbols` / `dependency_edges` and blast-radius contract checks belongs to **Phase 3B.2**.
- `DiffLimits` limits large diffs cleanly via `PARTIAL` status (`truncated = true`); future re-computation with expanded limits can set `replacePartial = true` on `WorkerChangeSetPersistenceRepository.persistChangeSet`.
- Multi-base criss-cross merges deterministically select a canonical primary `merge_base_sha` while recording `merge_base_count`.
