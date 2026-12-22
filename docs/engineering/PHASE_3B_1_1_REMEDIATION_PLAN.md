# Phase 3B.1.1 — Remediation Plan: Diff Engine Correctness & Resource Hardening

**Date:** 2026-12-22  
**Status:** Design & API Verification Complete — Ready for Incremental Implementation  
**Predecessor:** [PHASE_3B_1_ACCEPTANCE_AUDIT.md](file:///C:/Users/rehan/Quill/docs/engineering/PHASE_3B_1_ACCEPTANCE_AUDIT.md)  
**Verified Dependency:** `org.eclipse.jgit:7.8.0.202609011348-r`

---

## 1. JGit 7.8.0 API Verification Summary

Direct bytecode inspection (`javap -c -p`) against `org.eclipse.jgit:7.8.0.202609011348-r` established:

1. **Merge Strategy & Criss-Cross Virtual Merge Bases:**
   - `org.eclipse.jgit.merge.MergeStrategy` exposes `OURS`, `THEIRS`, `SIMPLE_TWO_WAY_IN_CORE`, `RESOLVE`, and `RECURSIVE` (`ThreeWayMergeStrategy`). There is no `ORT` field in JGit 7.8.0.
   - `RecursiveMerger` extends `ResolveMerger extends ThreeWayMerger extends Merger`:
     - Constructor `protected RecursiveMerger(Repository db, boolean inCore)` constructs `Merger`: `inserter = db.newObjectInserter()`, `reader = inserter.newReader()`, `walk = new RevWalk(reader)`. `Merger` does not implement `AutoCloseable`, so callers must explicitly close `walk`, `reader`, and `getObjectInserter()`.
     - `protected RevCommit getBaseCommit(RevCommit, RevCommit, int)` collects all LCAs via `RevFilter.MERGE_BASE`. When `mergeBases.size() == 1`, it returns that single commit. When `2 <= mergeBases.size() < MAX_BASES (200)`, it iteratively merges `b[0]` with `b[1..n-1]` in-core (`inCore = true`, invoking recursive `getBaseCommit(b0, bk, depth + 1)`) using `mergeTrees(..., true)` and synthesizes a deterministic virtual `RevCommit` via `createCommitForTree(resultTree, mergedBases)` (`mockAuthor` timestamp = `max(commitTime) + 1` UTC).
     - Tree/file-dir/submodule conflicts during ancestor merging throw `NoMergeBaseException(CONFLICTS_DURING_MERGE_BASE_CALCULATION)`. Exceeding `MAX_BASES (200)` throws `NoMergeBaseException(TOO_MANY_MERGE_BASES)`.
     - During `mergeTrees(..., ignoreConflicts = true)`, content-level conflicts still populate `ResolveMerger.unmergedPaths` (cleared before `getBaseCommit` returns), so overriding `mergeTrees` in a local subclass of `RecursiveMerger` lets Quill enforce step limits, cooperative deadline/cancellation checks, and explicit failure on ancestor content conflicts rather than emitting conflict-marker blobs into a virtual merge base.
2. **Rename Detection (`org.eclipse.jgit.diff.RenameDetector`):**
   - `new RenameDetector(Repository)` opens a new `repo.newObjectReader()` internally that is never closed by `RenameDetector`.
   - `public RenameDetector(ObjectReader reader, DiffConfig diffConfig)` reuses the caller-managed try-with-resources `ObjectReader`.
   - `setBigFileThreshold(int)` defaults to `52_428_800` (50 MiB); `setSkipContentRenamesForBinaryFiles(boolean)` defaults to `false`. Setting both prevents 50 MiB allocations and binary content scoring inside `RenameDetector`.
3. **Tree Scanning & Modes (`org.eclipse.jgit.diff.DiffEntry`, `org.eclipse.jgit.lib.FileMode`):**
   - `DiffEntry.scan(TreeWalk)` loops over the entire tree without a bound, and `breakModify` splits type changes into two entries (`DELETE` + `ADD` sharing the same path, which would collide on `uq_pr_files_change_set_path` if emitted concurrently).
   - Iterating `TreeWalk` with `TreeFilter.ANY_DIFF` directly allows stopping at `maxRawDiffEntries + 1`, periodic cooperative cancellation/deadline checks, and constructing one `DiffEntry` per path when `FileMode` type bits (`oldMode.getBits() & FileMode.TYPE_MASK`) differ from `(newMode.getBits() & FileMode.TYPE_MASK)`.
   - `FileMode.SYMLINK` and `FileMode.REGULAR_FILE` both return `Constants.OBJ_BLOB` from `getObjectType()`, whereas `(mode.getBits() & FileMode.TYPE_MASK)` distinguishes `TYPE_FILE`, `TYPE_SYMLINK`, `TYPE_TREE`, `TYPE_GITLINK`, and `TYPE_MISSING`.

---

## 2. Workstream Remediation Strategy

### Workstream 1 — HIGH-1: Criss-Cross Merge-Base Resolution

1. **New provenance enum `MergeBaseStrategy` (`dev.quill.engine.indexer.diff`)**:
   - `IDENTICAL_COMMIT` (`baseSha.equals(headSha)`), `SINGLE_LCA` (single merge base from `RevFilter.MERGE_BASE`), `RECURSIVE_VIRTUAL_BASE` (multi-LCA synthesis via JGit `RecursiveMerger`).
2. **Add `MergeBaseResolution` & `DiffFailureKind.CRISS_CROSS_MERGE_BASE_FAILED(false)`**:
   - Inspect LCAs with `RevFilter.MERGE_BASE`.
   - `0` LCAs -> `NO_MERGE_BASE` (permanent, zero two-dot fallback).
   - `1` LCA -> use `mergeBases.get(0).getTree()`, `strategy = SINGLE_LCA`, `mergeBaseCount = 1`.
   - `>= 2` LCAs -> run `AutoCloseable` `BoundedRecursiveMergeBaseResolver extends RecursiveMerger(repo, true)` (`resolveVirtualBase(baseCommit, headCommit)`):
     - Enforces `DiffLimits` cancellation/deadline (`ProgressMonitor` + `checkActive` on `mergeTrees`) and recursive step budget (`maxRecursiveMergeSteps = 200`).
     - Detects both `NoMergeBaseException` (`CONFLICTS_DURING_MERGE_BASE_CALCULATION`, `TOO_MANY_MERGE_BASES`) and any non-empty `unmergedPaths` content conflict, throwing non-retryable `DiffComputationException(CRISS_CROSS_MERGE_BASE_FAILED, ...)`—never synthesizing a conflicting virtual merge base with `<<<<<<<` markers or picking a single LCA by commit timestamp.
     - Parses `virtualCommit.getTree()` using the resolver's `ObjectReader` (so virtual in-core trees are readable immediately without requiring working-tree mutations or ref updates), closes `walk`, `reader`, and `inserter` cleanly in `finally`, and records `mergeBaseSha = virtualCommit.getId().name()`, `mergeBaseCount = lcas.size()`, `mergeBaseStrategy = RECURSIVE_VIRTUAL_BASE`.

### Workstream 2 — MED-1: Bounded Diff Scanning & Rename Detection

1. **Add `maxRawDiffEntries` to `DiffLimits`** (default `2_000`, configurable via `quill.diff.max-raw-diff-entries:2000`; keep 10-arg convenience constructor delegating cleanly).
2. **Replace `DiffEntry.scan(treeWalk)` with bounded `scanRawDiffEntriesBounded(...)`**:
   - Iterates `TreeWalk` (`recursive = true`, `TreeFilter.ANY_DIFF`), checks `checkActive(cancel, deadline)` every 64 entries, stops once `rawEntries.size() >= limits.maxRawDiffEntries() + 1` (overflow probe).
   - Constructs `DiffEntry` (preserving `oldId`, `newId`, `oldMode`, `newMode`, `oldPath`, `newPath`, `changeType` without splitting type-changes into duplicate-path `DELETE`+`ADD` pairs).
   - If raw entries exceed `maxRawDiffEntries`: caps at `maxChangedFiles`, marks `partial = true`, `truncationReason = "MAX_RAW_DIFF_ENTRIES_EXCEEDED"`, skips `RenameDetector` cleanly rather than running incomplete rename heuristics over truncated pairs.
3. **Fix `RenameDetector` lifecycle and bounds**:
   - Instantiate `new RenameDetector(reader, repo.getConfig().get(DiffConfig.KEY))` so no second `ObjectReader` leaks.
   - Set `renameDetector.setBigFileThreshold(limits.maxBlobBytesForDiff())`.
   - Set `renameDetector.setSkipContentRenamesForBinaryFiles(true)`.
   - Keep `renameDetector.setRenameLimit(limits.renameLimit())` and `renameDetector.isOverRenameLimit()` handling (`RENAME_LIMIT_EXCEEDED` -> `PARTIAL`).
4. **Hard vs cooperative timeouts**:
   - Document explicitly that `HistogramDiff.diff(...)` does not accept a `ProgressMonitor`, while `RevFilter.MERGE_BASE`, `BoundedRecursiveMergeBaseResolver`, `TreeWalk` scan, `RenameDetector.compute(reader, monitor)`, and per-file/batch loops all check `cancel`/`deadline` cooperatively, and `PrWorkspaceLease` (`FileChannel` + `Semaphore`) always unwinds on exit.

### Workstream 3 — MED-2: Canonical Change-Set Identity & `PARTIAL` Reprocessing (`V9` + Code + Spec)

1. **Flyway Migration `V9__pr_change_set_hardening.sql` (preserves V1–V8 immutable checksums):**
   - Add `merge_base_strategy VARCHAR(32) NOT NULL DEFAULT 'SINGLE_LCA' CHECK (merge_base_strategy IN ('IDENTICAL_COMMIT', 'SINGLE_LCA', 'RECURSIVE_VIRTUAL_BASE'))`.
   - Add `limits_fingerprint VARCHAR(64) NOT NULL DEFAULT 'legacy-v8'`.
   - Add `supersedes_change_set_id UUID NULL` with composite FK `(supersedes_change_set_id, pull_request_revision_id) REFERENCES pull_request_change_sets (id, pull_request_revision_id) ON DELETE SET NULL (supersedes_change_set_id)`.
   - Drop `uq_pr_change_sets_rev_merge_algo`, add `uq_pr_change_sets_rev_merge_algo_limits UNIQUE (pull_request_revision_id, merge_base_sha, algorithm_version, limits_fingerprint)` AND partial unique index `uq_pr_change_sets_single_completed ON pull_request_change_sets (pull_request_revision_id, merge_base_sha, algorithm_version) WHERE status = 'COMPLETED'`.
   - Extend `AbstractWorkersPostgresIntegrationTest` and `SchemaMigrationAndIntegrityIT` for V9.
2. **Canonical Identity & Limit Fingerprint (`DiffLimits.limitsFingerprint()`, `WorkerChangeSetPersistenceRepository.computeChangeSetKey`)**:
   - `limitsFingerprint = SHA-256("limits-v1:" + maxChangedFiles + ":" + maxRawDiffEntries + ":" + maxTotalDiffBytes + ":" + maxBlobBytesForDiff + ":" + maxPerFilePatchBytes + ":" + maxHunksPerFile + ":" + maxLinesPerHunk + ":" + renameLimit + ":" + contextLines)`.
   - Canonical versioned `change_set_key` (`quill-diff-v2:`):
     `SHA-256("quill-diff-v2:" + repositoryId + ":" + pullRequestId + ":" + pullRequestRevisionId + ":" + baseSha + ":" + headSha + ":" + mergeBaseSha + ":" + mergeBaseStrategy + ":" + algorithmVersion + ":" + limitsFingerprint)`.
   - Update `PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md` §2/§3 to reflect recursive merge-base resolution and `quill-diff-v2` + `limitsFingerprint`.
3. **Historical `PARTIAL` Preservation Policy**:
   - `hasReusableChangeSet(revisionId, algorithmVersion, limitsFingerprint)` and `findLatestReusableChangeSet(...)` reuse any `'COMPLETED'` change set (regardless of limits) OR a `'PARTIAL'` change set matching `limitsFingerprint`.
   - When `PARTIAL` exists only under a *different* `limitsFingerprint`, the worker computes with the new limits and inserts a **new** row (`supersedes_change_set_id = priorPartialId`), **never deleting historical `PARTIAL` rows or their files/hunks**.
   - Only `'FAILED'` or `'PENDING'` rows matching `(revisionId, mergeBaseSha, algorithmVersion, limitsFingerprint)` may be deleted & replaced on fenced retry.

### Workstream 4 — MED-4: Classification & Hunk Output Budgets

1. **File-mode type bits (`JGitDiffEngine.java`)**:
   - Compute `typeChanged` using `(oldMode.getBits() & FileMode.TYPE_MASK) != (newMode.getBits() & FileMode.TYPE_MASK)` (only when neither side is `MISSING`), accurately classifying `REGULAR_FILE (100644) <-> SYMLINK (120000)` as `TYPE_CHANGED` (`is_unsupported = true`, `SYMLINK_ENTRY`), while preserving `EXECUTABLE_FILE <-> REGULAR_FILE` (`TYPE_FILE == TYPE_FILE`) as `MODE_CHANGED` or `MODIFIED`.
2. **Account for `"\ No newline at end of file"` in hunk budgets**:
   - Check both line count and UTF-8 byte count *together* with any required `"\ No newline at end of file"` marker before appending that diff line + EOF marker (or fail truncation cleanly if even the marker pushes over `maxLinesPerHunk` or `maxPatchBytesForThisHunk`), guaranteeing rendered hunks never exceed configured limits while preserving accurate `oldMissingNewlineAtEof` / `newMissingNewlineAtEof` flags.

### Workstream 5 — Additional Audit Findings (`MED-3`, `LOW-1`, `LOW-2`)

1. **`MED-3`**: Document V8's verified zero-writer pre-upgrade invariant in `PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md` & `PHASE_3B_1_1_IMPLEMENTATION_REPORT.md` (and note V9 uses safe defaults/backfill so existing V8 rows upgrade cleanly).
2. **`LOW-1`**: Add exact `hunkHeader` / `patchExcerpt` assertions for multi-hunk modifications and modified renames in `JGitDiffEngineTest`, plus reverse-order (`rev2` before `rev1`) and concurrent same-revision worker tests in `AnalyzePrDiffWorkerIT`.
3. **`LOW-2`**: Remove unused `recordFailedChangeSet` from `WorkerChangeSetPersistenceRepository` and document why `analysis_jobs` (`status = 'FAILED'`, `error_message`, `attempt_count`) is the single authoritative failure record (`WorkerChangeSetPersistenceIT` seeds a `'FAILED'` DB row directly to verify recovery).

---

## 3. Execution Order

1. **Migration & Design Sync**: Create `V9__pr_change_set_hardening.sql`, update `AbstractWorkersPostgresIntegrationTest`, update `SchemaMigrationAndIntegrityIT`, update `PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md`.
2. **Diff Engine Hardening (`engines/code-indexer`)**: Add `MergeBaseStrategy`, update `DiffLimits`, `ThreeDotDiffResult`, `DiffFailureKind.CRISS_CROSS_MERGE_BASE_FAILED`, and `JGitDiffEngine` (recursive merge base, bounded `TreeWalk`, `RenameDetector(reader, config)`, `FileMode.TYPE_MASK`, EOF budget accounting), plus comprehensive unit tests in `JGitDiffEngineTest`.
3. **Persistence & Worker Integration (`apps/workers`)**: Update `WorkspaceConfiguration`, `WorkerChangeSetPersistenceRepository`, `PullRequestDiffService`, `AnalyzePrPlaceholderHandler`, `AnalyzePrHandlerTest`, `WorkerChangeSetPersistenceIT`, and `AnalyzePrDiffWorkerIT`.
4. **Full Verification & Report**: Run `.\mvnw.cmd clean verify -T 1C` (all 7 modules, 0 Checkstyle violations) and write `docs/engineering/PHASE_3B_1_1_IMPLEMENTATION_REPORT.md`.
