# Phase 3B.1.0 — PR Diff Ingestion & Immutable Change-Set Architecture & Schema Design

**Status:** Approved Design Blueprint for Phase 3B.1 Implementation  
**Date:** 2026-12-22  
**Modules Affected:** `engines/code-indexer`, `apps/backend` (Flyway migration `V8` + `SchemaMigrationAndIntegrityIT`), `apps/workers`  

---

## 1. Purpose & Architectural Scope

Phase 3B.1 establishes deterministic, bounded, immutable pull-request diff ingestion inside Quill's existing modular monolith without introducing external brokers, graph databases, new language parsers, or Phase 3B.2 semantic symbol mapping.

Every `ANALYZE_PR` job already resolves an immutable `pull_request_revisions` record `(pull_request_id, repository_id, base_sha, head_sha)`. Phase 3B.1 computes the exact three-dot (`merge_base_sha -> head_sha`) structural and textual diff via Eclipse JGit (`7.8.0.202609011348-r`), persists normalized immutable change-set, file, and hunk records into PostgreSQL (`V8`), and preserves all Phase 3B.0.2 worker fencing and `READY` snapshot immutability guarantees.

---

## 2. Three-Dot Diff Semantics & Merge-Base Resolution

### 2.1 Why Three-Dot (`merge_base_sha -> head_sha`)
GitHub webhook `pull_request.base.sha` captures the target branch tip at event time, which may advance independently after the PR branched. A naive two-dot `base_sha -> head_sha` tree diff would falsely treat target-branch commits as PR reversions.

For a `pull_request_revisions` row `(base_sha, head_sha)`:
1. Resolve exact `ObjectId`s for `base_sha` and `head_sha` and parse both as `RevCommit` objects via `RevWalk` (no mutable branch refs).
2. If `base_sha.equals(head_sha)`: `merge_base_sha = base_sha`, `merge_base_strategy = IDENTICAL_COMMIT` (`merge_base_count = 1`), yielding an empty change set (`0` files).
3. Otherwise configure JGit `RevWalk` with `RevFilter.MERGE_BASE`, marking `baseCommit` and `headCommit` as start commits, and collect all LCA commits returned by `RevWalk`.
4. **Explicit failure on absent merge base:** If zero merge-base commits exist (disconnected/orphan histories or missing ancestry), fail explicitly with non-retryable `DiffComputationException(DiffFailureKind.NO_MERGE_BASE)`. **Never silently fall back to `base_sha -> head_sha`.**
5. **Single vs Criss-Cross Merge Bases:**
   - When exactly one LCA exists: `merge_base_strategy = SINGLE_LCA`, `mergeBaseSha = lca.getId().name()`, `merge_base_count = 1`.
   - When multiple LCAs exist (criss-cross history): synthesize a deterministic in-core virtual merge base using JGit `RecursiveMerger` (`MergeStrategy.RECURSIVE` with explicit step and cancellation bounds), recording `merge_base_strategy = RECURSIVE_VIRTUAL_BASE`, `merge_base_count = lcas.size()`, and `merge_base_sha = virtualCommit.getId().name()`. If recursive synthesis encounters tree or content conflicts between ancestors or exceeds bounds, fail explicitly with non-retryable `DiffComputationException(DiffFailureKind.CRISS_CROSS_MERGE_BASE_FAILED)`. Never sort LCAs by commit timestamp and diff against a single arbitrary ancestor.
6. Execute tree comparison between `mergeBaseCommit.getTree()` (old side) and `headCommit.getTree()` (new side) inside JGit's object reader without mutating working-tree `HEAD`.

---

## 3. Immutable Change-Set Identity & Historical `PARTIAL` Preservation

Each computed PR diff produces an immutable, limit-fingerprinted `pull_request_change_sets` identity:

```text
limits_fingerprint = SHA-256(
    "limits-v1:" + maxChangedFiles + ":" + maxRawDiffEntries + ":" + maxTotalDiffBytes + ":"
    + maxBlobBytesForDiff + ":" + maxPerFilePatchBytes + ":" + maxHunksPerFile + ":"
    + maxLinesPerHunk + ":" + renameLimit + ":" + contextLines
)

change_set_key = SHA-256(
    "quill-diff-v2:" + repositoryId + ":" + pullRequestId + ":" + pullRequestRevisionId + ":"
    + baseSha + ":" + headSha + ":" + mergeBaseSha + ":" + mergeBaseStrategy + ":"
    + algorithmVersion + ":" + limitsFingerprint
)
```

- `algorithmVersion`: `"jgit-histogram-v1"` (JGit `HistogramDiff` + `RawTextComparator.DEFAULT` + bounded `RenameDetector`).
- **Immutability & Idempotency Rules:**
  - `change_set_key` is globally `UNIQUE`.
  - Composite unique `(pull_request_revision_id, merge_base_sha, algorithm_version, limits_fingerprint)` (`V9`) prevents duplicate rows for the same configuration, while `uq_pr_change_sets_single_completed` guarantees at most one `COMPLETED` row per `(revision, merge_base, algorithm)`.
  - Once a change set reaches `COMPLETED`, repeated analysis of that revision reuses it immutably regardless of subsequent limit changes.
  - Once a change set reaches `PARTIAL`, it is reused idempotently under the matching `limits_fingerprint`. When configured limits change (`limits_fingerprint` differs), a deliberate recomputation persists a new row linked via `supersedes_change_set_id` **without deleting historical `PARTIAL` rows or their files/hunks**.
  - Only `FAILED` or `PENDING` rows for matching `(revision, merge_base, algorithm, limits_fingerprint)` may be replaced on fenced retry; authoritative failure tracking lives on `analysis_jobs`.

---

## 4. File Change Classification (Verified JGit 7.8.0 Capabilities)

Inspected `org.eclipse.jgit:7.8.0.202609011348-r` (`DiffEntry.ChangeType`, `DiffFormatter`, `RenameDetector`, `RawText`, `FileMode`, `ObjectLoader`):

- JGit `DiffEntry.ChangeType` provides `{ADD, MODIFY, DELETE, RENAME, COPY}`. `RenameDetector` computes rename scores (`0..100`) between unpaired `DELETE` and `ADD` entries up to `setRenameLimit(int)` without inventing copy detection. `DiffEntry` exposes `oldPath`, `newPath`, `oldMode`, `newMode`, `oldId`, `newId`, `score`, and `changeType`.
- `FileMode` distinguishes `REGULAR_FILE (100644)`, `EXECUTABLE_FILE (100755)`, `SYMLINK (120000)`, `GITLINK (160000 / submodule)`, `TREE (040000)`, and `MISSING (000000)`.
- `RawText.isBinary(InputStream)` inspects NUL bytes in prefix bytes safely via streaming `ObjectLoader.openStream()`.

### Deterministic Classification Mapping (`DiffFileChangeType`)

| Classification | Detection Rule | Hunk Extraction & Metadata |
|---|---|---|
| `UNSUPPORTED` | `GITLINK` (submodule), `SYMLINK`, `TREE`, missing/corrupt non-blob object, or text blob > `maxBlobBytesForDiff` (when neither binary nor pure mode change) | `is_unsupported = true`, `unsupported_reason` set (`SUBMODULE_ENTRY`, `SYMLINK_ENTRY`, `TREE_ENTRY`, `NON_BLOB_OBJECT`, `OVERSIZED_BLOB`), `0` hunks. Never masquerades as ordinary text modification. |
| `TYPE_CHANGED` | `oldMode != MISSING && newMode != MISSING` and JGit `FileMode.getObjectType()` differs (e.g., regular file <-> symlink/gitlink) | `is_unsupported = true` when special object involved, `old_file_mode` + `new_file_mode` recorded, `0` text hunks. |
| `BINARY` | `RawText.isBinary` true on old or new blob prefix (`8 KiB` streamed prefix) and not `RENAMED`/`COPIED` | `is_binary = true`, `0` text hunks, `old_blob_sha` / `new_blob_sha` preserved (`old_blob_sha == null` if added binary, `new_blob_sha == null` if deleted binary). |
| `RENAMED` | `DiffEntry.ChangeType.RENAME` (preserves `previousPath`, `filePath`, `renameScore`). If renamed blob is binary, sets `is_binary = true` with `0` text hunks; otherwise computes edit hunks between old and new text! | Preserves both `previous_path` and `file_path` + `rename_score`. |
| `COPIED` | Mapped strictly if JGit emits `DiffEntry.ChangeType.COPY`; never synthesized heuristically | Preserves `previous_path` and `file_path` + `rename_score`. |
| `MODE_CHANGED` | `ChangeType.MODIFY` with `oldId.equals(newId)` and differing file modes (`100644 <-> 100755`) | `0` hunks; `old_file_mode` + `new_file_mode` persisted. |
| `ADDED` | `ChangeType.ADD` (text blob within size limit) | Hunks generated against `RawText.EMPTY_TEXT`; `old_file_mode = null`, `new_file_mode` preserved. |
| `DELETED` | `ChangeType.DELETE` (text blob within size limit) | Hunks generated against `RawText.EMPTY_TEXT`; `old_file_mode` preserved, `new_file_mode = null`. |
| `MODIFIED` | `ChangeType.MODIFY` (text blob changed; preserves `old_file_mode` & `new_file_mode` if exec bit also toggled) | Hunks computed via JGit `HistogramDiff`. |

All paths are validated/normalized (`/` separators, rejecting path traversal or control/NUL violations via workspace safety invariants) while supporting Unicode paths without shell quoting issues (`setQuotePaths(false)` / raw `DiffEntry` paths).

---

## 5. Normalized Hunk Model

Each text hunk for `ADDED`, `MODIFIED`, `DELETED`, `RENAMED` (non-binary), or `COPIED` (non-binary) files is extracted from `EditList` (`HistogramDiff`) grouped with `contextLines = 3` (configurable):

- **`hunkIndex`**: 0-based order within the file.
- **`hunkKey`**: `SHA-256(filePath + ":" + oldStartLine + ":" + oldLineCount + ":" + newStartLine + ":" + newLineCount + ":" + patchExcerpt)`.
- **`oldStartLine`, `oldLineCount`**, **`newStartLine`, `newLineCount`**: exact 1-based unified diff coordinates (`0` start line when `lineCount == 0` for pure insertions/deletions).
- **`hunkHeader`**: e.g. `@@ -12,4 +12,7 @@`.
- **`patchExcerpt`**: bounded unified diff lines (`' '`, `'-'`, `'+'` prefixed lines plus optional `\ No newline at end of file`), bounded by `maxLinesPerHunk` and `maxPerFilePatchBytes`.
- **`oldMissingEofNewline` / `newMissingEofNewline`**: populated accurately using `RawText.isMissingNewlineAtEnd()`.
- **`truncated` / `truncationReason`**: explicitly flagged when per-hunk line limits or per-file/total patch byte limits truncate output.
- **No unbounded full-patch columns:** `pull_request_files.patch` stays `NULL` (or strictly capped summary), with normalized bounded excerpts stored in `pull_request_file_hunks` capped at `maxPerFilePatchBytes` and `maxTotalDiffBytes`.

---

## 6. Resource Limits & Completeness Policy

| Limit | Default | Operational Guard |
|---|---|---|
| `maxChangedFiles` | `500` | Marks change set `PARTIAL` (`truncated = true`, `MAX_FILES_EXCEEDED`) once file cap is hit |
| `maxRawDiffEntries` | `2_000` | Bounds raw `TreeWalk` entries scanned prior to rename detection (`MAX_RAW_DIFF_ENTRIES_EXCEEDED`) |
| `maxBlobBytesForDiff` | `1_048_576` (1 MiB) | Streams only 8 KiB prefix for binary check; oversized text classified `UNSUPPORTED` (`OVERSIZED_BLOB`), marks change set `PARTIAL` |
| `maxPerFilePatchBytes` | `262_144` (256 KiB) | Stops buffering additional hunk excerpts for that file (`hunks_truncated = true`, `MAX_FILE_PATCH_BYTES`), marks change set `PARTIAL` |
| `maxTotalDiffBytes` | `5_242_880` (5 MiB) | Stops extracting further patch excerpts across remaining files (`MAX_TOTAL_DIFF_BYTES`), marks change set `PARTIAL` |
| `maxHunksPerFile` | `200` | Stops extracting extra hunks for that file (`hunks_truncated = true`, `MAX_HUNKS_PER_FILE`), marks change set `PARTIAL` |
| `maxLinesPerHunk` | `500` | Bounds lines buffered per hunk (`MAX_LINES_PER_HUNK`), marks hunk & file truncated and change set `PARTIAL` |
| `renameLimit` | `1_000` | Passed to `RenameDetector.setRenameLimit(1000)`; if `renameDetector.isOverRenameLimit()`, marks change set `PARTIAL` (`RENAME_LIMIT_EXCEEDED`) |
| `maxProcessingDuration` | `30s` | Enforced via cooperative `ProgressMonitor` polling cancellation + wall-clock deadline -> fails/aborts cleanly |
| `persistenceBatchSize` | `200` | Batch size for JDBC `pull_request_files` and `pull_request_file_hunks` inserts |

**Completeness Policy:** Limit-driven truncation (`PARTIAL`) NEVER claims `COMPLETED`. Structural/Git failures (`REVISION_NOT_FOUND`, `NO_MERGE_BASE`, `CORRUPTED_WORKSPACE`, `IO_ERROR`, timeout) fail (`FAILED`) and throw typed exceptions rather than emitting incomplete change sets as valid.

---

## 7. Database Schema Design (`V8` & `V9` Hardening)

Inspecting `V1`–`V7` confirms `pull_request_files` (V4) had zero writers and zero rows in any environment prior to `V8` (`PullRequestReadJdbcRepository` and `GitHubWebhookService` never touched `pull_request_files`; this pre-upgrade invariant is required for `V8` and verified across all V1–V7 schemas). Rather than creating a redundant file table, `V8` extends `pull_request_files` and anchors it under `pull_request_change_sets` with child `pull_request_file_hunks`, and `V9__pr_change_set_hardening.sql` adds `merge_base_strategy`, `limits_fingerprint`, `supersedes_change_set_id`, and `uq_pr_change_sets_single_completed`:

1. **`pull_request_change_sets` (`V8` + `V9`):**
   - Keys/provenance: `id`, `repository_id`, `pull_request_id`, `pull_request_revision_id`, `analysis_job_id`, `change_set_key (UNIQUE)`, `base_sha`, `head_sha`, `merge_base_sha`, `merge_base_count`, `merge_base_strategy ('IDENTICAL_COMMIT' | 'SINGLE_LCA' | 'RECURSIVE_VIRTUAL_BASE')`, `diff_strategy ('THREE_DOT_MERGE_BASE')`, `algorithm_version`, `limits_fingerprint`, `supersedes_change_set_id`.
   - Version FKs: `base_repository_version_id`, `head_repository_version_id` (`FOREIGN KEY (..., repository_id) REFERENCES repository_versions (id, repository_id) ON DELETE SET NULL (...)`).
   - Isolation constraints: `uq_pr_change_sets_id_repo (id, repository_id)`, `uq_pr_change_sets_rev_merge_algo_limits (pull_request_revision_id, merge_base_sha, algorithm_version, limits_fingerprint)`, partial unique index `uq_pr_change_sets_single_completed WHERE status = 'COMPLETED'`, composite FKs to `pull_requests (id, repository_id)`, `pull_request_revisions (id, pull_request_id)` & `(id, repository_id)`, and `analysis_jobs (id, pull_request_revision_id)`.
   - Status & bounds: `status IN ('PENDING', 'COMPLETED', 'PARTIAL', 'FAILED')`, counts (`total_files_changed`, `total_additions`, `total_deletions`, `total_hunks`, `total_patch_bytes`, `binary_file_count`, `unsupported_file_count`), `truncated`, `truncation_reason`, `error_message`, `created_at`, `completed_at`. `analysis_jobs` remains the authoritative failure record for `ANALYZE_PR`.
2. **`pull_request_files` (V4 Extended in V8):**
   - Adds `repository_id`, `change_set_id`, `file_index`, `old_file_mode`, `new_file_mode`, `old_blob_sha`, `new_blob_sha`, `rename_score`, `is_binary`, `is_unsupported`, `unsupported_reason`, `hunks_truncated`, `patch_bytes`.
   - Expands `change_type` CHECK to `('ADDED', 'MODIFIED', 'DELETED', 'RENAMED', 'COPIED', 'TYPE_CHANGED', 'BINARY', 'MODE_CHANGED', 'UNSUPPORTED')`.
   - Replaces `uq_pr_files_revision_path` with `uq_pr_files_change_set_path (change_set_id, file_path)` and `uq_pr_files_id_repo (id, repository_id)` + composite FK `(change_set_id, repository_id) -> pull_request_change_sets (id, repository_id) ON DELETE CASCADE`.
3. **`pull_request_file_hunks` (New):**
   - Normalized hunk table referencing `(pull_request_file_id, repository_id) -> pull_request_files (id, repository_id) ON DELETE CASCADE` and `(change_set_id, repository_id) -> pull_request_change_sets (id, repository_id) ON DELETE CASCADE`, with `uq_pr_file_hunks_file_order (pull_request_file_id, hunk_index)` and `uq_pr_file_hunks_file_key (pull_request_file_id, hunk_key)`.

---

## 8. Worker Lifecycle Integration (`ANALYZE_PR`)

1. `AnalyzePrPlaceholderHandler` validates `PrIngestionContext` (`requireValidPullRequestContext`).
2. Checks both:
   - `head` version via `acquireOrReuseVersionForIndexing(repoId, headSha, fencing, NORMAL_REUSE)` (reuses `READY`/`PARTIAL`, defers `CONCURRENT_INDEXING_IN_PROGRESS`).
   - Change-set existence via `WorkerChangeSetPersistenceRepository.hasReusableChangeSet(revisionId, algorithmVersion)`.
   - **Zero-clone fast reuse:** If `head` version is reused (`!shouldIndex()`) **and** a `COMPLETED`/`PARTIAL` change set already exists for `revisionId`, return immediately without cloning Git.
3. Otherwise acquire `PrWorkspaceLease` (`acquireForPullRequestContext` -> ensures `baseSha` and `headSha` exist via exact SHA fetch and checks out `headSha`):
   - If `head` version needs indexing (`shouldIndex()`): run `RepositoryIndexingOrchestrator.indexWorkspace(job, lease, cancellationToken)` (`READY`/`PARTIAL`, fenced).
   - Ensure `baseSha` is resolved locally inside `lease.ensureRevisionAvailable(ctx.baseSha())`.
   - Look up optional existing `base_repository_version_id` (`SELECT id FROM repository_versions WHERE repository_id = ? AND commit_sha = ?`, read-only — **never creates, resets, or downgrades any `repository_versions` row!**).
   - Compute bounded three-dot diff via `JGitDiffEngine` / `GitRepositoryClient` (`mergeBaseSha -> headSha`) inside `lease` (before closing `lease`), respecting `BatchCancellationToken` and `DiffLimits`.
   - Persist change set, files, and hunks atomically via `WorkerChangeSetPersistenceRepository` protected by **job-level `FOR UPDATE` fencing** (`assertActiveJobLease(fencing)` using `clock_timestamp()` — does **not** touch or lock-fail on an already-`READY` `head` `repository_versions` row!).
4. Record bounded Micrometer metrics (`quill.diff.duration`, `quill.diff.rename_detection.duration`, `quill.diff.files.changed`, `quill.diff.hunks.total`, `quill.diff.patch.bytes`, `quill.diff.files.binary`, `quill.diff.changeset.partial`, `quill.diff.changeset.failed`) with zero unbounded labels (no repo IDs, paths, or SHAs).

---

## 9. Security Invariants

- Reuses `GitHubAppCredentialProvider`, `RemoteRepositoryValidator` (SSRF/host/redirect checks), `WorkspacePathGuard`, `FileChannelWorkspaceLockProvider`, and `GitRevisionResolver` exact-SHA resolution.
- Normalizes and validates every `DiffEntry` path (no NUL bytes, no `..` traversal segments).
- Never logs source patch content, blob bytes, private keys, or installation access tokens.
- Never mutates or resets `READY` `repository_versions` snapshots.
