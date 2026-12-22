# Phase 3B.1.1 — Implementation Report: Diff Engine Correctness & Resource Hardening

**Status:** COMPLETE — `.\mvnw.cmd clean verify -T 1C` passed across **7/7 Maven modules** (`0 Checkstyle violations`, `125 unit tests + 59 integration tests = 184 passed, 0 failures, 0 skipped`)  
**Audit Remediated:** [PHASE_3B_1_ACCEPTANCE_AUDIT.md](file:///C:/Users/rehan/Quill/docs/engineering/PHASE_3B_1_ACCEPTANCE_AUDIT.md)  
**Plan:** [PHASE_3B_1_1_REMEDIATION_PLAN.md](file:///C:/Users/rehan/Quill/docs/engineering/PHASE_3B_1_1_REMEDIATION_PLAN.md)  
**Design Doc Updated:** [PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md](file:///C:/Users/rehan/Quill/docs/engineering/PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md)  
**Scope Boundary:** Phase 3B.2 (symbol change attribution, impact graph, AI review findings, frontend) has **not** been started.

---

## 1. JGit 7.8.0 APIs Verified & Used

Direct bytecode verification (`javap -c -p`) against `org.eclipse.jgit:7.8.0.202609011348-r`:

- `org.eclipse.jgit.merge.MergeStrategy.RECURSIVE` & `org.eclipse.jgit.merge.RecursiveMerger` (`MAX_BASES = 200`, `getBaseCommit(RevCommit, RevCommit)`, `mergeTrees(AbstractTreeIterator, RevTree, RevTree, boolean)`, `createCommitForTree(...)`, `ResolveMerger.unmergedPaths`, `org.eclipse.jgit.errors.NoMergeBaseException`). Note: JGit 7.8.0 does not expose `MergeStrategy.ORT`.
- `org.eclipse.jgit.diff.RenameDetector(ObjectReader, DiffConfig)` + `setBigFileThreshold(int)` + `setSkipContentRenamesForBinaryFiles(boolean)` + `setRenameLimit(int)` + `isOverRenameLimit()`.
- `org.eclipse.jgit.treewalk.TreeWalk` (`setRecursive(true)`, `TreeFilter.ANY_DIFF`), `org.eclipse.jgit.lib.FileMode.TYPE_MASK`.

---

## 2. Before / After Remediation Summary

| Finding | Before (Phase 3B.1) | After (Phase 3B.1.1) |
|---|---|---|
| **HIGH-1: Criss-Cross Merge Bases** | `resolveMergeBase` sorted multiple LCAs by `(commitTime DESC, name ASC)` and picked `mergeBases.get(0)`, risking false PR attribution of secondary-ancestor changes. | Added `MergeBaseStrategy` (`IDENTICAL_COMMIT`, `SINGLE_LCA`, `RECURSIVE_VIRTUAL_BASE`). When `> 1` LCA exists, `BoundedRecursiveMergeBaseResolver` (`extends RecursiveMerger(repo, true)`) synthesizes an in-core virtual merge base via `getBaseCommit` with `ignoreConflicts = false`, step budget `200`, and cooperative cancellation/deadline checks. Conflicting common ancestors or step/limit overflow fail explicitly with non-retryable `DiffFailureKind.CRISS_CROSS_MERGE_BASE_FAILED`. |
| **MED-1: Bounded Diff Scanning & `RenameDetector`** | `DiffEntry.scan(treeWalk)` buffered entire tree diff before `maxChangedFiles`; `new RenameDetector(repo)` leaked an internal `ObjectReader` and kept 50 MiB default threshold & binary scoring active. | Replaced `DiffEntry.scan` with `scanRawDiffEntriesBounded(...)` capped at `DiffLimits.maxRawDiffEntries` (`2_000` default) with periodic `checkActive` calls; on overflow, marks `PARTIAL` (`MAX_RAW_DIFF_ENTRIES_EXCEEDED`) and skips `RenameDetector` rather than running over truncated candidates. Switched to `new RenameDetector(activeReader, diffConfig)` with `setBigFileThreshold(maxBlobBytesForDiff)` and `setSkipContentRenamesForBinaryFiles(true)`. |
| **MED-2: Identity Formula & `PARTIAL` Recompute** | `computeChangeSetKey` omitted `"quill-diff-v1:"`, `pullRequestId`, and `baseSha`; `PARTIAL` rows were reused permanently even if `DiffLimits` increased, and V8 constrained `(revision, merge_base, algorithm)`. | Standardized `DiffLimits.limitsFingerprint()` (`limits-v1:...`) and canonical `"quill-diff-v2:"` `change_set_key` across code & [PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md](file:///C:/Users/rehan/Quill/docs/engineering/PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md). Added Flyway **V9** (`merge_base_strategy`, `limits_fingerprint`, `supersedes_change_set_id`, `uq_pr_change_sets_rev_merge_algo_limits`, `uq_pr_change_sets_single_completed`). Increased limits persist a linked new row while preserving historical `PARTIAL` rows & their files/hunks untouched. |
| **MED-3: V8 Upgrade Safety** | V8 altered `pull_request_files` assuming zero pre-existing V4 rows without documenting the invariant explicitly. | Documented verified zero-writer V1–V7 invariant; shipped V9 non-destructively using safe defaults without mutating immutable V1–V8 Flyway checksums. |
| **MED-4: Classification & Hunk EOF Budgets** | `REGULAR_FILE <-> SYMLINK` (`OBJ_BLOB == OBJ_BLOB`) fell into `UNSUPPORTED` instead of `TYPE_CHANGED`; `RenameDetector.breakModifies` could split type-changes into duplicate-path entries; EOF notices bypassed hunk line/byte checks. | `hasModeTypeChanged` checks `FileMode.TYPE_MASK`, same-path type-change entries bypass `RenameDetector` to emit single `TYPE_CHANGED` entries (`uq_pr_files_change_set_path`-safe), and `HunkBudgetState` accounts for `"\ No newline at end of file"` line and UTF-8 bytes before appending. |
| **LOW-1 & LOW-2: Test Depth & Failure Truth** | Missing exact multi-hunk `hunkHeader`/`patchExcerpt` checks, reverse-order / concurrent same-revision ITs, and unused `recordFailedChangeSet`. | Added exact multi-hunk & modified-rename assertions in `JGitDiffEngineTest`, true reverse-order & concurrent `ANALYZE_PR` execution in `AnalyzePrDiffWorkerIT`, and removed unused `recordFailedChangeSet` (`analysis_jobs` is the single authoritative failure record). |

---

## 3. Changed Files

- **New:**
  - `apps/backend/src/main/resources/db/migration/V9__pr_change_set_hardening.sql`
  - `engines/code-indexer/src/main/java/dev/quill/engine/indexer/diff/MergeBaseStrategy.java`
  - `docs/engineering/PHASE_3B_1_1_REMEDIATION_PLAN.md`
  - `docs/engineering/PHASE_3B_1_1_IMPLEMENTATION_REPORT.md`
- **Modified Production Code:**
  - `engines/code-indexer/src/main/java/dev/quill/engine/indexer/diff/DiffComputationException.java` — Added `CRISS_CROSS_MERGE_BASE_FAILED(false)`.
  - `engines/code-indexer/src/main/java/dev/quill/engine/indexer/diff/DiffLimits.java` — Added `maxRawDiffEntries` and deterministic `limitsFingerprint()`.
  - `engines/code-indexer/src/main/java/dev/quill/engine/indexer/diff/ThreeDotDiffResult.java` — Added `MergeBaseStrategy mergeBaseStrategy`.
  - `engines/code-indexer/src/main/java/dev/quill/engine/indexer/diff/JGitDiffEngine.java` — Implemented bounded scanning, recursive virtual merge-base synthesis, `RenameDetector(reader, config)`, `FileMode.TYPE_MASK`, and strict EOF budget accounting.
  - `apps/workers/src/main/java/dev/quill/workers/ingestion/WorkspaceConfiguration.java` — Exposed `quill.diff.max-raw-diff-entries` (`2000`) on `DiffLimits` bean.
  - `apps/workers/src/main/java/dev/quill/workers/persistence/WorkerChangeSetPersistenceRepository.java` — Updated `quill-diff-v2:` key, `limits_fingerprint`-aware `hasReusableChangeSet` / `findLatestReusableChangeSet`, historical `PARTIAL` preservation via `supersedes_change_set_id`, and removed unused `recordFailedChangeSet`.
  - `apps/workers/src/main/java/dev/quill/workers/diff/PullRequestDiffService.java` — Passed `diffLimits` / `limitsFingerprint()` and mapped `CRISS_CROSS_MERGE_BASE_FAILED` to `PermanentJobFailureException`.
- **Modified Documentation & Tests:**
  - `docs/engineering/PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md`
  - `engines/code-indexer/src/test/java/dev/quill/engine/indexer/diff/JGitDiffEngineTest.java`
  - `apps/backend/src/test/java/dev/quill/backend/persistence/SchemaMigrationAndIntegrityIT.java`
  - `apps/workers/src/test/java/dev/quill/workers/AbstractWorkersPostgresIntegrationTest.java`
  - `apps/workers/src/test/java/dev/quill/workers/execution/AnalyzePrHandlerTest.java`
  - `apps/workers/src/test/java/dev/quill/workers/persistence/WorkerChangeSetPersistenceIT.java`
  - `apps/workers/src/test/java/dev/quill/workers/execution/AnalyzePrDiffWorkerIT.java`

---

## 4. Database Migration Impact (`V9`)

- Flyway `V9__pr_change_set_hardening.sql` extends `pull_request_change_sets` non-destructively with defaults (`merge_base_strategy DEFAULT 'SINGLE_LCA'`, `limits_fingerprint DEFAULT 'legacy-v8'`, nullable `supersedes_change_set_id`), replaces `uq_pr_change_sets_rev_merge_algo` with `uq_pr_change_sets_rev_merge_algo_limits`, and adds partial unique index `uq_pr_change_sets_single_completed`.
- All V1–V8 migrations remain untouched and verified across both backend and worker test harnesses.

---

## 5. Verification & Regression Tests

Executed full build after all edits:

```powershell
.\mvnw.cmd clean verify -T 1C
```

- **Result:** `BUILD SUCCESS` across **7/7 Maven modules** (`02:08 min` wall clock), **0 Checkstyle violations**.
- **Unit Tests (Surefire — 125 passed, 0 failures, 0 errors, 0 skipped):**
  - `quill-code-indexer` (**54**), including `JGitDiffEngineTest` (**5**): exact multi-hunk `hunkHeader` (`@@ -1,4 +1,4 @@`, `@@ -7,4 +7,4 @@`) & `patchExcerpt` verification; large binary classification (`BINARY`, not `OVERSIZED_BLOB`), binary rename, bidirectional `REGULAR_FILE <-> SYMLINK` (`TYPE_CHANGED`); tight EOF budgets (`patchBytes <= 20`, lines `<= 2`), `MAX_RAW_DIFF_ENTRIES_EXCEEDED`, `RENAME_LIMIT_EXCEEDED`, `MAX_FILES_EXCEEDED`, `OVERSIZED_BLOB`; criss-cross `RECURSIVE_VIRTUAL_BASE` asserting **no ancestor (`A.java`/`B.java`) or target (`TargetOnly.java`) leakage**; conflicting ancestor synthesis (`CRISS_CROSS_MERGE_BASE_FAILED`), cancellation mid-synthesis, missing commits, and orphan commits.
  - `quill-dependency-graph` (**8**), `quill-hybrid-retrieval` (**2**), `quill-review-engine` (**2**), `quill-backend` (**21**), `quill-workers` (**38**, including `AnalyzePrHandlerTest`: **4**).
- **Integration Tests (Failsafe against PostgreSQL 17 Testcontainers — 59 passed, 0 failures, 0 errors, 0 skipped):**
  - `quill-backend` (**26**), including `SchemaMigrationAndIntegrityIT` (**3**): validates Flyway V1–V9, `uq_pr_change_sets_single_completed` uniqueness enforcement, and cross-revision `fk_pr_change_sets_supersedes` rejection.
  - `quill-workers` (**33**), including:
    - `WorkerChangeSetPersistenceIT` (**4**): deterministic `quill-diff-v2:` identity vectors across all dimensions, `FAILED` recovery + cancellation rollback, idempotent same-limit `PARTIAL` reuse, **concurrent increased-limit recomputation preserving historical `PARTIAL` row & files/hunks via `supersedes_change_set_id`**, stale-worker rejection, and cross-repo FK rejection.
    - `AnalyzePrDiffWorkerIT` (**2**): end-to-end 3-dot worker execution with `merge_base_strategy` & `limits_fingerprint`, true reverse-order execution (`revOoo2` before `revOoo1`), concurrent 2-worker execution on the same revision via `WorkerJobExecutor`, permanent `NO_MERGE_BASE` failure, 120-file benchmark, and 25-file `PARTIAL` limit test.
    - `RepositoryVersionImmutabilityIT` (**7**), `IndexRepositoryWorkerIT` (**6**), `WorkerExecutionIT` (**5**), `PrivateGitHttpAuthenticationIT` (**3**), `QuillWorkersContextIT` (**2**), `WorkerReferencePersistenceIT` (**2**), `JavaAstExtractionServiceIT` (**1**), `WorkerSymbolPersistenceIT` (**1**).
- **Total:** **184 tests executed, 0 failures, 0 errors, 0 skipped**.

---

## 6. Resource Bounds & Known Limitations

- Cooperative cancellation and deadline checks execute across `RevFilter.MERGE_BASE`, `BoundedRecursiveMergeBaseResolver.mergeTrees`, `TreeWalk` scanning (every 64 entries, stopped at `maxRawDiffEntries`), `RenameDetector.compute(reader, monitor)`, and per-file/hunk/batch loops.
- `DiffAlgorithm.HISTOGRAM.diff(...)` inside JGit does not accept a `ProgressMonitor` and cannot be preempted mid-call on pathological blobs within `maxBlobBytesForDiff`; deadline exceedance is detected immediately when `diff(...)` returns and `PrWorkspaceLease` closes cleanly on unwind.
- Phase 3B.2 remains unstarted pending explicit user approval.
