# Quill — Phase 3B.1 Post-Implementation Acceptance Audit

**Audit Type:** Read-Only Architecture, Correctness, Security & Resource-Safety Audit  
**Target Milestone:** Phase 3B.1 — PR Diff Ingestion & Immutable Change Set Foundation  
**Executive Verdict:** **PASS WITH GAPS**  
**Phase 3B.2 Recommendation:** **CONDITIONAL GO** — Core V8 schema, worker ownership fencing, `READY` snapshot immutability, and single-base three-dot diff ingestion are sound for Phase 3B.2 development, **subject to fixing HIGH-1 (criss-cross merge-base semantics) and MEDIUM-1 (`RenameDetector` / `DiffEntry.scan` resource bounds) before production rollout on large or complex Git histories.**

---

## 1. Executive Summary

Phase 3B.1 delivered deterministic JGit three-dot diff computation (`JGitDiffEngine`), V8 immutable change-set persistence (`pull_request_change_sets`, extended `pull_request_files`, `pull_request_file_hunks`), PostgreSQL `FOR UPDATE` job-lease fencing (`assertActiveJobLeaseOnly`), read-only `READY` snapshot preservation, zero-clone repeat-job reuse, and bounded `quill.diff.*` Micrometer metrics.

However, direct code and JGit bytecode inspection identified **1 HIGH** and **4 MEDIUM / 2 LOW** gaps across criss-cross merge-base correctness, JGit memory/resource bounding, change-set key divergence from the approved design spec, migration assumptions on non-empty V4 tables, and minor classification/test-assertion gaps.

---

## 2. Findings Summary (Prioritized)

| ID | Severity | Area | Summary | Source Reference |
|---|---|---|---|---|
| **HIGH-1** | **HIGH** | Three-Dot Semantics | Multi-merge-base (criss-cross) resolution sorts LCAs by `(commitTime DESC, name ASC)` and diffs against one ancestor tree rather than a recursive virtual merge base, which can falsely report already-merged ancestor changes as PR diffs. | `JGitDiffEngine.resolveMergeBase` |
| **MED-1** | **MEDIUM** | Resource Bounds & DoS | `DiffEntry.scan(treeWalk)` buffers all changed paths before `maxChangedFiles`; `new RenameDetector(repo)` opens an unclosed internal `ObjectReader` and leaves `bigFileThreshold = 50 MiB` & binary-content skips unconfigured; `HistogramDiff` cannot check cancellation/timeout mid-call. | `JGitDiffEngine.computeThreeDotDiff`, `scanRawDiffEntries`, `processEntry` |
| **MED-2** | **MEDIUM** | Change-Set Identity & `PARTIAL` Reuse | `computeChangeSetKey` omits `"quill-diff-v1:"`, `pullRequestId`, and `baseSha` specified in `PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md`; `PARTIAL` change sets are permanently reused by `hasReusableChangeSet` even if `DiffLimits` increases, and `replacePartial=true` is unexposed. | `WorkerChangeSetPersistenceRepository.computeChangeSetKey`, `hasReusableChangeSet`, `persistChangeSet` |
| **MED-3** | **MEDIUM** | V8 Migration Safety | `V8__pr_change_sets_and_diff_hunks.sql` adds `NOT NULL` columns (`repository_id`, `change_set_id`) to `pull_request_files` without defaults or backfill; safe only when `pull_request_files` has zero pre-existing rows. | `V8__pr_change_sets_and_diff_hunks.sql` |
| **MED-4** | **MEDIUM** | Classification & Hunk Limits | `REGULAR_FILE <-> SYMLINK` reports `UNSUPPORTED` instead of `TYPE_CHANGED` (`getObjectType()` returns `OBJ_BLOB` for both); `"\ No newline at end of file"` lines bypass byte/line counters in `renderHunkBody`. | `JGitDiffEngine.processEntry`, `renderHunkBody` |
| **LOW-1** | **LOW** | Test Assertion Depth | Tests do not assert exact `patchExcerpt` / `hunkHeader` coordinates on multi-hunk modifications, `COPIED` entries, criss-cross non-leakage, or reverse-order (`rev2` before `rev1`) / concurrent multi-job execution on the same revision. | `JGitDiffEngineTest`, `AnalyzePrDiffWorkerIT` |
| **LOW-2** | **LOW** | `FAILED` State Recording | Production `PullRequestDiffService` never calls `recordFailedChangeSet`; failed diff attempts are recorded only on `analysis_jobs`. | `PullRequestDiffService.computeAndPersist`, `WorkerChangeSetPersistenceRepository.recordFailedChangeSet` |

---

## 3. Detailed Audit Findings & Source Verification

### 3.1 Three-Dot Correctness & Criss-Cross Merge Bases (CRITICAL)

- **Verified Three-Dot Implementation (`JGitDiffEngine.java`):**
  - `validateSha` validates strict 40-char SHA format via `RemoteRepositoryValidator.validateCommitSha`.
  - `parseCommit` resolves exact `ObjectId.fromString(sha)` commits via `RevWalk`—no branch refs (`refs/heads/*`, `HEAD`) are used.
  - Missing commits raise non-retryable `DiffComputationException(REVISION_NOT_FOUND)`; non-commit objects raise `INVALID_REVISION`.
  - Identical SHAs (`baseSha.equals(headSha)`) short-circuit cleanly in `resolveMergeBase` to `MergeBaseResolution(baseCommit, 1)` and return an empty file list (`partial = false`).
  - Distinct commits configure `RevWalk` with `RevFilter.MERGE_BASE`, marking `baseCommit` and `headCommit` as start commits.
  - Zero merge bases raise non-retryable `DiffComputationException(NO_MERGE_BASE)`—**no silent two-dot fallback exists**.
  - Tree comparison compares `mergeBaseCommit.getTree()` against `headCommit.getTree()`, excluding target-branch-only commits made after PR branch divergence.

- **Special Investigation — Criss-Cross Merge Bases (`HIGH-1`):**
  - Code (`JGitDiffEngine.resolveMergeBase`, lines 234–239):
    ```java
    mergeBases.sort(Comparator
            .comparingInt(RevCommit::getCommitTime)
            .reversed()
            .thenComparing(c -> c.getId().name()));
    return new MergeBaseResolution(mergeBases.get(0), mergeBases.size());
    ```
  - **Correctness Analysis:** Deterministic selection is **not semantically correct** for criss-cross merges:
    1. When `C1` and `C2` are incomparable best common ancestors of `base` (`M1`) and `head` (`M2`), `M1` already contains changes from *both* `C1` and `C2`.
    2. Diffing `C1.tree -> M2.tree` (whichever single ancestor has newer `commitTime`, an untrusted non-monotonic clock field in Git commits) falsely classifies commits introduced on `C2` (already merged into `base`) as changes introduced by `head`.
    3. GitHub PR diffs and modern Git (`git merge-tree --merge-base` / recursive merge strategy) synthesize a virtual merge base by recursively merging common ancestors (`RecursiveMerger`), rather than arbitrarily picking one LCA by commit timestamp.
  - **Test Assessment:** `JGitDiffEngineTest.shouldHandleMissingCommitsNoMergeBaseIdenticalShasCrissCrossAndCancellation` only asserts `crissCross.mergeBaseCount() >= 2` and that `"HeadOnly.java"` is present; it never verifies that `A.java`/`B.java` from the unpicked ancestor were excluded from the PR diff. Therefore, current tests establish determinism, **not** criss-cross semantic correctness.
  - **Recommendation:** Merge multiple LCAs in-core using JGit's `MergeStrategy.RECURSIVE` to build a virtual merge-base tree when `mergeBases.size() > 1` (with an explicit bounded limit on recursion depth / merge conflicts, marking conflicts/ambiguity cleanly rather than silently guessing by committer timestamp).

---

### 3.2 Change-Set Identity & Immutability (CRITICAL)

- **Discrepancy Resolution:**
  - `docs/engineering/PHASE_3B_1_0_DIFF_INGESTION_DESIGN.md` (§3) specifies:
    `SHA-256("quill-diff-v1:" + pullRequestId + ":" + baseSha + ":" + headSha + ":" + mergeBaseSha + ":" + algorithmVersion)`
  - Actual implementation (`WorkerChangeSetPersistenceRepository.computeChangeSetKey`, lines 270–282) & `docs/engineering/PHASE_3B_1_PR_DIFF_INGESTION.md` compute:
    ```java
    repositoryId + ":" + pullRequestRevisionId + ":" + mergeBaseSha + ":" + headSha + ":" + algorithmVersion
    ```
- **Identity & Constraint Audit:**
  - Within PostgreSQL, `pull_request_revision_id` is uniquely constrained to `(pull_request_id, base_sha, head_sha)` (`uq_pr_revisions_pr_shas`) and scoped to both `pull_request_id` (`uq_pr_revisions_id_pr`) and `repository_id` (`uq_pr_revisions_id_repo`). Therefore, the implemented `change_set_key` includes sufficient relational identity to avoid collisions across repositories, PRs, bases, heads, merge bases, and `algorithmVersion`.
  - Still, deviating from the approved design spec's preimage (`"quill-diff-v1:"` domain tag, `pullRequestId`, `baseSha`) is a **`MEDIUM` (`MED-2`) spec inconsistency** that should be aligned (either update the formula with a deliberate algorithm/key version or update the design spec to match).
- **Immutability, Retries & Replacement:**
  - `uq_pr_change_sets_key` (`change_set_key`) and `uq_pr_change_sets_rev_merge_algo (pull_request_revision_id, merge_base_sha, algorithm_version)` prevent duplicate rows.
  - Under `persistChangeSet(..., replacePartial = false, ...)`, existing `'COMPLETED'` and `'PARTIAL'` rows are returned read-only (`reused = true`) without touching files or hunks.
  - `'FAILED'` and `'PENDING'` rows are deleted (`ON DELETE CASCADE`) and atomically re-inserted inside the fenced transaction.
  - Concurrent retries serialize on `SELECT id FROM pull_request_revisions ... FOR UPDATE`, preventing duplicate inserts or interleaving.
  - Changing `baseSha`, `headSha` (new `pull_request_revisions` row), `mergeBaseSha`, or `algorithmVersion` produces new immutable change-set rows while preserving all historical rows.
  - **Gap (`MED-2`):** Because `hasReusableChangeSet` and `findLatestReusableChangeSet` accept `status IN ('COMPLETED', 'PARTIAL')` unconditionally without encoding limit metadata, bumping `quill.diff.*` limits in production will never automatically recompute an earlier `PARTIAL` revision unless a re-run path explicitly passes `replacePartial = true` (which deletes the prior `PARTIAL` row in place).

---

### 3.3 Diff Classification Correctness

Inspected `JGitDiffEngine.processEntry` (lines 262–417):

- **Preserved Metadata:** `filePath`, `previousPath` (populated for `RENAME`/`COPY`), `oldFileMode`, `newFileMode`, `oldBlobSha`, `newBlobSha`, `renameScore` (`0..100` for `RENAME`/`COPY`), `language`, `binary`, `unsupported`, and `unsupportedReason` are consistently mapped.
- **Confirmed Correct Behaviors:**
  - Binary files (`RawText.isBinary` over an 8 KiB prefix stream) never enter `HistogramDiff` and emit 0 hunks; binary renames keep `RENAMED` with `is_binary = true` and `hunks = []`.
  - Submodules (`GITLINK`, `SUBMODULE_ENTRY`), symlinks (`SYMLINK`, `SYMLINK_ENTRY`), and tree entries (`TREE`, `TREE_ENTRY`) are intercepted before blob loading (`detectSpecialUnsupportedReason`) and never treated as regular source files.
  - Pure mode changes (`100644 <-> 100755` with identical blob SHA) classify as `MODE_CHANGED` with 0 hunks.
  - Rename-with-modification (`ChangeType.RENAME` with `score < 100`) keeps `RENAMED`, `previousPath`, `renameScore`, **and** extracts text hunks.
  - Modified-with-mode-change preserves both modes and classifies as `MODIFIED` with hunks.
  - Empty files (`byte[0]`) avoid JGit `RawText.EMPTY_TEXT.isMissingNewlineAtEnd() == true` via `oldText.size() > 0` / `newText.size() > 0`.
  - Paths are normalized (`\` -> `/`), NUL bytes, leading `/`, and `..` segments are rejected (`CORRUPT_OBJECT`), while Unicode filenames work directly.
  - `COPIED` is mapped strictly from `DiffEntry.ChangeType.COPY` without heuristic synthesis.
- **Classification Gaps (`MED-4`):**
  1. `oldMode.getObjectType() != newMode.getObjectType()` fails to detect `TYPE_CHANGED` for regular file (`100644`) <-> symlink (`120000`) transitions because both share `Constants.OBJ_BLOB` in Git. Such transitions still safely mark `is_unsupported = true` (`SYMLINK_ENTRY`), but report `UNSUPPORTED` instead of `TYPE_CHANGED`.
  2. `new RenameDetector(repo)` inherits `DiffConfig` from `.git/config` in the cloned repository; while `JGitRepositoryClient` never sets `diff.renames = copies`, an unexpected `.git/config` would propagate directly to `RenameDetector`.

---

### 3.4 Hunk Correctness

Inspected `extractBoundedHunks` and `renderHunkBody` (lines 419–674):

- **Verified:**
  - `oldStartLine` / `oldLineCount` / `newStartLine` / `newLineCount` follow unified-diff rules (`0` start line when count is `0`, 1-based otherwise).
  - Adjacent edits within `2 * contextLines` (`6` lines by default) merge into one hunk cleanly (`closeInOld || closeInNew` with `curA < edit.getBeginA() && curB < edit.getBeginB()`).
  - `cleanDisplayLine` strips trailing `\r` cleanly for CRLF normalization without altering line indexing.
  - `hunkKey = SHA-256(filePath + ":" + oldStartLine + ":" + oldLineCount + ":" + newStartLine + ":" + newLineCount + ":" + patchExcerpt)` is deterministic and bound to `(pull_request_file_id, hunk_key)`.
  - Truncation flags (`truncated`, `truncationReason`, `hunksTruncated`) are explicitly set whenever file/hunk/byte caps trigger.
- **Gaps (`MED-4`, `LOW-1`):**
  - `renderHunkBody` appends `"\\ No newline at end of file"` (`appendLine(sb, "\\ No newline at end of file")`) **after** checking `lineCount` and `nextBytes`, without adding the notice's bytes (~28 bytes per notice) or line to `currentBytes` / `lineCount`. Tight byte/line caps on no-EOF files can therefore exceed `maxPatchBytesForThisHunk` / `maxLinesPerHunk` slightly.
  - `JGitDiffEngineTest` asserts exact coordinates on `Added.java` (`0,0 +1,3`) and hunk count/EOF flags, but does not assert exact `patchExcerpt` strings, `hunkHeader` format, or coordinates on multi-hunk modifications or modified renames.

---

### 3.5 Resource Bounds & Denial-of-Service Resistance (`MED-1`)

Inspected `DiffLimits.java`, `JGitDiffEngine.java`, and Eclipse JGit `7.8.0.202609011348-r` (`RenameDetector` bytecode via `javap -c -p`):

| Bound | Configured Default | Real Memory / CPU Enforcement Assessment |
|---|---|---|
| `maxChangedFiles` | `500` | **Partial (`MED-1`):** Checked in the loop at line 127 *after* `DiffEntry.scan(treeWalk)` has already buffered **every** changed entry across the tree into memory and run `RenameDetector`. A 200k-file commit allocates full `List<DiffEntry>` before truncation kicks in. |
| `maxBlobBytesForDiff` | `1_048_576` (1 MiB) | **Strong on diff, weak on rename (`MED-1`):** Checked cleanly *after* streaming 8 KiB binary detection and *before* `ObjectLoader.getBytes(...)` (prevents OOM on oversized text blobs during diffing). However, `RenameDetector` is **not** configured with `setBigFileThreshold(limits.maxBlobBytesForDiff())` (defaults to **50 MiB** = `52_428_800` in JGit `RenameDetector`) and does **not** set `setSkipContentRenamesForBinaryFiles(true)`. |
| `maxPerFilePatchBytes` / `maxTotalDiffBytes` | `262_144` / `5_242_880` | **Enforced with tiny EOF variance (`MED-4`):** Enforced incrementally while buffering hunks (modulo uncounted `"\ No newline at end of file"` strings). |
| `maxHunksPerFile` / `maxLinesPerHunk` | `200` / `500` | **Enforced incrementally** while constructing `DiffHunk`s (`PARTIAL` on truncation). |
| `renameLimit` | `1_000` | **Bounded via `RenameDetector.setRenameLimit(1000)`**, marking `overRenameLimit` -> `PARTIAL` (`RENAME_LIMIT_EXCEEDED`). Note: `999 x 999` still evaluates up to ~1M pairs in JGit `SimilarityMatrix`. |
| `maxProcessingDuration` & cancellation | `30s` | **Cooperative only (`MED-1`):** Checked via `DeadlineProgressMonitor` inside `RenameDetector.compute(reader, monitor)`, merge-base iteration, and the file loop. **`DiffAlgorithm.HISTOGRAM.diff(...)` takes no `ProgressMonitor`**; pathological ~1 MiB inputs cannot be preempted until `diff(...)` finishes. Also `new RenameDetector(repo)` opens an unclosed `ObjectReader` (should use `new RenameDetector(reader, ...)`). |
| Workspace lock behavior on timeout | N/A | **Safe unwind:** Because diff runs synchronously inside `try (var lease = ...)` in `AnalyzePrPlaceholderHandler`, `TIMEOUT`/`CANCELLED` exceptions unwind and release `FileChannel` + `Semaphore` locks immediately once the blocking JGit call returns. |

---

### 3.6 Persistence Integrity & Concurrency (Sections 6 & 8)

Inspected `WorkerChangeSetPersistenceRepository.java`, `WorkerFileInventoryRepository.java`, and `V8__pr_change_sets_and_diff_hunks.sql`:

1. **Ownership Fencing & Transaction Boundaries:**
   - `persistChangeSet` is `@Transactional` and immediately calls `fileInventoryRepository.assertActiveJobLeaseOnly(fencing)`, executing `SELECT status, worker_id, attempt_count FROM analysis_jobs WHERE id = ? FOR UPDATE` + post-lock `lease_expires_at >= clock_timestamp()`. Lock remains held until transaction commit/rollback.
   - Next locks `pull_request_revisions WHERE id = ? AND pull_request_id = ? AND repository_id = ? FOR UPDATE`, serializing concurrent writers on the same revision and enforcing composite ownership.
2. **Batching & Rollback:**
   - `pull_request_files` and `pull_request_file_hunks` insert in configurable JDBC batches (`persistenceBatchSize`, default `200`).
   - `cancellationCheck.getAsBoolean()` is checked before persistence and before every file/hunk batch; triggering throws `JobOwnershipLostException` (`RuntimeException`) and rolls back the entire transaction cleanly—no partial `pull_request_change_sets`, `pull_request_files`, or `pull_request_file_hunks` escape.
3. **V8 Migration & Referential Integrity:**
   - Composite FKs enforce isolation across `repositories`, `pull_requests`, `pull_request_revisions`, `analysis_jobs` (`ON DELETE SET NULL (analysis_job_id)`), and `repository_versions` (`ON DELETE SET NULL (base_repository_version_id)` / `(head_repository_version_id)`).
   - `pull_request_file_hunks` enforces composite FKs against both `pull_request_files (id, repository_id)` / `(id, change_set_id)` and `pull_request_change_sets (id, repository_id)` (`ON DELETE CASCADE`).
   - `PullRequestReadJdbcRepository` only joins `pull_requests` + `pull_request_revisions` + `analysis_jobs` + `review_findings`; no existing PR read endpoint is broken by V8.
   - **Migration Caveat (`MED-3`):** Adding `NOT NULL` `repository_id` and `change_set_id` directly to `pull_request_files` succeeds on empty/V1–V7 schemas (verified zero writers existed prior to V8) but would fail if pre-existing orphan rows existed in `pull_request_files`.

---

### 3.7 Worker Lifecycle Correctness

Inspected `AnalyzePrPlaceholderHandler.java` and `PullRequestDiffService.java`:

- Exact `PrIngestionContext(repositoryId, fullName, pullRequestId, revisionId, baseSha, headSha)` is validated before acquisition.
- Concurrent indexing of `headSha` defers via `ConcurrentVersionIndexingException` before workspace cloning.
- Fast zero-clone reuse triggers **only** when `!acquisition.shouldIndex()` (`READY`/`PARTIAL`) **AND** `pullRequestDiffService.hasReusableChangeSet(ctx.revisionId())` is `true`.
- When `head` is already `READY` and change set is absent, workspace is leased solely to compute/persist the PR diff (`indexingOrchestrator` is skipped; `READY` snapshot stays 100% immutable).
- `findVersionId` for `base_repository_version_id` and `head_repository_version_id` is strictly read-only—never creates, resets, or downgrades any `repository_versions` row.
- `try (var lease = ingestionService.acquireForPullRequestContext(ctx))` guarantees lease release on all exit paths.
- Exception translation cleanly separates retryable (`TIMEOUT` -> `LOCK_TIMEOUT`, `IO_ERROR` -> `IO_ERROR`), permanent (`INVALID_REVISION`, `REVISION_NOT_FOUND`, `NO_MERGE_BASE`, `CORRUPT_OBJECT` -> `PermanentJobFailureException`), and ownership loss (`CANCELLED` -> `JobOwnershipLostException`).
- `PARTIAL` diffs always persist `status = 'PARTIAL'` (`truncated = true`), never `'COMPLETED'`.

---

## 4. Test Coverage Matrix

| Test Suite & Method | Real Systems Exercised | Exact Behavior & Key Assertions | Regressions Caught | Remaining Gaps |
|---|---|---|---|---|
| `JGitDiffEngineTest.shouldComputeThreeDotDiffIgnoringUnrelatedTargetBranchCommits` | Real JGit repo (`@TempDir`) | Advances target branch (`Shared.java`, `UnrelatedBaseOnly.java`); asserts `mergeBaseSha == ancestorSha`, `mergeBaseCount == 1`, `files.size() == 1` (`Feature.java` `ADDED`). | Target-branch bleed into PR diff (2-dot regression). | — |
| `JGitDiffEngineTest.shouldClassifyAddedModifiedDeletedRenamedAndModifiedRenameAccurately` | Real JGit repo | Asserts `ADDED`, `DELETED`, `MODIFIED` (2 hunks), pure `RENAMED` (`score=100`, 0 hunks), modified `RENAMED` (1 hunk), and `0,0 -> 1,3` coords on `Added.java`. | Misclassification, lost `previousPath`, missing rename hunks. | Exact `patchExcerpt` & non-zero `MODIFIED`/`RENAMED` line numbers, `COPIED` entries. |
| `JGitDiffEngineTest.shouldHandleBinaryEmptyModeUnicodeCrlfNoEofSymlinkAndSubmoduleEntries` | Real JGit repo + `DirCache` | Asserts `BINARY`, empty `ADDED`, `MODE_CHANGED` (`100644->100755`), `UNSUPPORTED` (`SYMLINK_ENTRY`, `SUBMODULE_ENTRY`), Unicode paths, CRLF, no-EOF flags & notice. | Binary hunks, empty-file EOF bug, symlink/submodule indexing. | `REGULAR_FILE <-> SYMLINK` mode transition case. |
| `JGitDiffEngineTest.shouldEnforceResourceLimitsAndMarkResultPartialInsteadOfCompleted` | Real JGit repo | Tests `OVERSIZED_BLOB`, `MAX_FILES_EXCEEDED`, `maxTotalDiffBytes`; asserts `partial == true` and truncation reason/bounds. | Truncated diffs saved as `COMPLETED`. | Rename limit overflow (`RENAME_LIMIT_EXCEEDED`), timeout during compute, EOF notice byte overshoot. |
| `JGitDiffEngineTest.shouldHandleMissingCommitsNoMergeBaseIdenticalShasCrissCrossAndCancellation` | Real JGit repo + `ObjectInserter` | Tests identical SHAs, criss-cross (`mergeBaseCount >= 2`), missing SHA -> `REVISION_NOT_FOUND`, orphan commit -> `NO_MERGE_BASE`, cancel flag -> `CANCELLED`. | Silent 2-dot fallback on missing/orphan SHAs. | **Criss-cross ancestor leakage (`A.java`/`B.java`)** not asserted (**HIGH-1**). |
| `SchemaMigrationAndIntegrityIT` (3 tests) | PostgreSQL 17 (Testcontainers + Flyway V1–V8) | Asserts V1–V8 versions, V8 tables, cross-repo `head_repository_version_id` FK rejection, cross-repo hunk FK rejection, cascade delete cleanup. | Bad Flyway order, cross-repo/PR leak. | Non-empty `pull_request_files` upgrade path. |
| `WorkerChangeSetPersistenceIT` (3 tests) | PostgreSQL 17 (Testcontainers + Spring TX) | Tests idempotent reuse, same-head/diff-base, new-head history preservation, changed merge base, `FAILED` replacement, mid-batch cancellation TX rollback, `PARTIAL` preservation & `replacePartial=true`, stale-worker rejection, cross-repo FK failure. | Duplicate change sets, orphaned hunks on rollback, stale worker writes, FK leaks. | — |
| `AnalyzePrHandlerTest` (4 tests) | Mockito mocks | Verifies zero-clone skip when version `READY` + change set exists; diff-only execution when `READY` without change set; concurrent defer; `InOrder` lifecycle + lease close. | Cloning when already reusable; resetting `READY`; missing lease close. | Mock-only (complemented by ITs). |
| `RepositoryVersionImmutabilityIT.shouldKeepReadyVersionImmutableAndReuseAcrossIndexAndAnalyzeJobs` | PostgreSQL 17 + Redis + local JGit | Verifies `ANALYZE_PR` preserves `READY` `v1` (`indexedAt`, files, symbols, refs, edges untouched) while computing PR change set, and 2nd `ANALYZE_PR` achieves 0 workspace clones. | `ANALYZE_PR` clobbering `READY` snapshots. | — |
| `AnalyzePrDiffWorkerIT` (2 tests) | PostgreSQL 17 + Redis + JGit + `WorkerJobExecutor` | End-to-end 3-dot isolation; `base_repository_version_id` reuse without creation; zero-clone repeat; multi-revision history preservation; bounded metrics without repo/path/SHA tags; permanent `NO_MERGE_BASE` fail (1 attempt); cancellation rollback; **120-file PR benchmark**; 25-file `PARTIAL` limit test. | Worker pipeline wiring bugs, wrong retry policy, unbounded metric cardinality. | Concurrent 2-worker `ANALYZE_PR` race on exact same `revision_id` via `WorkerJobExecutor`; out-of-order `rev2` before `rev1` execution; limit truncation through `WorkerJobExecutor`. |

---

## 5. Required Fixes Before Production Hardening

1. **Fix `HIGH-1` (Criss-Cross Merge-Base Semantics):** Replace `mergeBases.get(0)` commit-time sorting in `JGitDiffEngine.resolveMergeBase` with recursive multi-base tree merging (`MergeStrategy.RECURSIVE` in-core) when `mergeBases.size() > 1`, plus tests verifying ancestor changes already present in `base` are never reported as PR additions/modifications.
2. **Fix `MED-1` (`RenameDetector` & `DiffEntry.scan` Bounds):**
   - Construct `new RenameDetector(reader, repo.getConfig().get(DiffConfig.KEY))` so no unclosed `ObjectReader` leaks.
   - Set `renameDetector.setBigFileThreshold(limits.maxBlobBytesForDiff())` and `renameDetector.setSkipContentRenamesForBinaryFiles(true)`.
   - Bound tree scanning via streaming `TreeWalk` iteration capped at `limits.maxChangedFiles() + 1` (or explicit raw-entry limit) rather than unbounded `DiffEntry.scan(treeWalk)`.
3. **Align `MED-2` (`change_set_key` & `PARTIAL` re-compute policy):** Align `computeChangeSetKey` with the approved design spec (or update the spec) and define how limit increases reprocess `PARTIAL` change sets without breaking idempotency.
4. **Fix `MED-4` (Classification & EOF Bytes):** Detect symlink <-> regular file mode changes via `(oldMode.getBits() & FileMode.TYPE_MASK) != (newMode.getBits() & FileMode.TYPE_MASK)` and account for `"\ No newline at end of file"` line/byte budgets in `renderHunkBody`.

---

## 6. Explicit Phase 3B.2 Decision

**Decision: CONDITIONAL GO for Phase 3B.2 (Diff-to-Symbol Mapping & Impact Attribution).**

Phase 3B.2 can safely build against `pull_request_change_sets`, `pull_request_files`, and `pull_request_file_hunks` immediately because V8 schema integrity, `READY` version immutability, job-level `FOR UPDATE` fencing, and single-base three-dot coordinates are solid. **High-1 and Med-1 must be resolved as a focused hardening follow-up (`Phase 3B.1.1`) before enabling autonomous PR analysis against large or criss-cross enterprise Git repositories.**
