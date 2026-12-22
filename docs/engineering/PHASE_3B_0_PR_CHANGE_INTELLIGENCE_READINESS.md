# Quill — Phase 3B.0: PR Change Intelligence Architecture & Readiness Audit

**Status:** Architecture & Readiness Audit Only (No production code, migrations, or dependencies modified)  
**Date:** 2026-12-21  
**Project Root:** `C:\Users\rehan\Quill`

> **Notation used throughout this audit:**
> - **IMPLEMENTED:** Verified in current source code, Flyway migrations (`V1`–`V7`), and tests.
> - **PARTIALLY IMPLEMENTED / GAP:** Infrastructure or schema exists in part, but behavior is placeholder, incomplete, or unsafe for Phase 3B without targeted updates.
> - **PROPOSED:** Architectural design and incremental rollout plan for Phases `3B.1`–`3B.4`.

---

## 1. Existing Pull Request Lifecycle (Observed Implementation)

### 1.1 Webhook Ingress & Event Dispatch (**IMPLEMENTED**)
Inspected `GitHubWebhookController.java`, `GitHubWebhookService.java`, `GitHubWebhookSignatureVerifier.java`, and `V4__webhooks_pr_revisions_and_jobs.sql`:

1. `POST /api/webhooks/github` requires `X-GitHub-Delivery`, `X-GitHub-Event`, and `X-Hub-Signature-256` (HMAC-SHA256 verified over raw request bytes with constant-time comparison before JSON parsing).
2. `GitHubWebhookService.processWebhook(...)` records `SHA-256(rawPayload)` + sanitized JSON metadata (`event`, `action`, `github_installation_id`, `github_repo_id`, `repository_full_name`, `pr_number`, `base_sha`, `head_sha`) into `webhook_deliveries` (`ON CONFLICT (github_delivery_id) DO NOTHING`). Duplicate deliveries immediately return `"DUPLICATE"` (`202 Accepted`).
3. Supported `pull_request` actions are `opened`, `synchronize`, `reopened`, `edited`, and `closed`. Installation and repository must both be `ACTIVE` and matched (`repository.installation_id == installation.id`), else `"IGNORED"`.

### 1.2 Exact Lifecycle Behavior by GitHub Event

| Event / Scenario | Observed Database & Job Behavior (`GitHubWebhookService`) | Status |
|---|---|---|
| **PR `opened`** | Upserts `pull_requests` (`UNIQUE(repository_id, github_pr_number)`), creates revision `revision_number = 1` in `pull_request_revisions` (`UNIQUE(pull_request_id, base_sha, head_sha)`), sets `pull_requests.latest_revision_id`, inserts `ANALYZE_PR` job in `analysis_jobs` (`idempotency_key = "analyze-pr:" + repoId + ":" + revisionId`), notifies Redis after commit. | **IMPLEMENTED** |
| **PR `synchronize` / new commit pushed** | Resolves or inserts a new `pull_request_revisions` row (`MAX(revision_number) + 1`) for the new `(base_sha, head_sha)`. If not out-of-order (`eventUpdatedAt >= pr.updated_at`), updates `latest_revision_id` and executes `cancelSupersededPendingJobs`, marking `PENDING` jobs for prior revisions of that PR `CANCELLED` (already `RUNNING` jobs are *not* forcibly cancelled by the webhook). Enqueues `ANALYZE_PR` for the new revision. | **IMPLEMENTED** (`RUNNING` jobs finish asynchronously; findings stay isolated by `pull_request_revision_id`) |
| **PR `edited` / `reopened`** | Reuses existing `pull_request_revisions` row when `(base_sha, head_sha)` is unchanged. If not out-of-order, updates PR title/branches/state (`OPEN`). Because `uq_analysis_jobs_active_idempotency` applies only `WHERE status IN ('PENDING', 'RUNNING')`, a title-only `edited` or `reopened` event when no active job is running creates a redundant `ANALYZE_PR` job for the unchanged SHA pair. | **PARTIALLY IMPLEMENTED / GAP** (title/body edits trigger unnecessary re-analysis) |
| **PR `closed` / `merged`** | Sets `pull_requests.state` to `'MERGED'` when `pull_request.merged == true`, else `'CLOSED'`; updates `latest_revision_id` if newer; cancels all `PENDING` jobs for the PR (`cancelSupersededPendingJobs(prId, null)`). Returns `"PROCESSED_CLOSED"`. | **IMPLEMENTED** |
| **Duplicate webhook delivery** | Rejected at `webhook_deliveries` `UNIQUE(github_delivery_id)`; zero mutations to `pull_requests`, `pull_request_revisions`, or `analysis_jobs`. Different delivery IDs carrying the same `(base_sha, head_sha)` while a `PENDING`/`RUNNING` job exists are deduplicated by `uq_analysis_jobs_active_idempotency` (`"ALREADY_QUEUED"`). | **IMPLEMENTED** |
| **Out-of-order webhook delivery** | Detected via `eventUpdatedAt.isBefore(pr.getUpdatedAt())`. Preserves `pull_requests.latest_revision_id`, `state`, and `title`, skips superseding jobs, and ignores out-of-order deliveries for existing revisions (while still recording newly observed revisions cleanly). | **IMPLEMENTED** |

### 1.3 Worker Execution & Placeholder Gap (**PARTIALLY IMPLEMENTED**)
Inspected `WorkerJobExecutor.java`, `WorkerJobRepository.java`, `AnalyzePrPlaceholderHandler.java`, `IndexRepositoryHandler.java`, `RepositoryIndexingOrchestrator.java`, and `PullRequestReadJdbcRepository.java`:

- **`INDEX_REPOSITORY`:** Implemented end-to-end (`IndexRepositoryHandler` -> `RepositoryIngestionService` -> `RepositoryIndexingOrchestrator` -> `FileDiscoveryService` -> `JavaAstExtractionService` -> `PersistingJavaAstChunkConsumer` -> `WorkerReferenceResolutionService`).
- **`ANALYZE_PR` (`AnalyzePrPlaceholderHandler`):** Despite indexing `head_sha` end-to-end, it is **strictly a head-snapshot indexer**, NOT a PR diff or change analyzer:
  1. Acquires `PrWorkspaceLease` via `ingestionService.acquireForPullRequestJob(job)`, which checks that `base_sha` exists in Git (`ensureRevisionAvailable(baseSha)`) and checks out `head_sha` (`checkoutExactRevision(headSha)`).
  2. Executes `RepositoryIndexingOrchestrator.indexWorkspace(...)` on **`head_sha` only** and sets `analysis_jobs.repository_version_id` to the head `repository_versions.id`.
  3. **`base_sha` is never indexed or diffed.**
  4. **`pull_request_files` (V4) has zero writers anywhere in the codebase.**
  5. **`review_findings` and `finding_evidence` (V5) have zero writers** (verified `PullRequestReadJdbcRepository` queries them, returning `findings = []`).

---

## 2. Existing Git & Diff Capabilities Audit

Inspected `engines/code-indexer/pom.xml`, `JGitRepositoryClient.java`, `GitRepositoryClient.java`, `GitRevisionResolver.java`, `RepositoryWorkspaceManager.java`, `FileChannelWorkspaceLockProvider.java`, `WorkspacePathGuard.java`, `RemoteRepositoryValidator.java`, and `RepositoryIngestionException.java`.

### 2.1 Verified JGit Capabilities (`org.eclipse.jgit:7.8.0.202609011348-r`)
- **Pure Java Git (zero shell execution, zero Git hooks):** `JGitRepositoryClient` executes clone, fetch, commit validation, and detached-HEAD reset (`ResetType.HARD` + `git.clean()`) inside the JVM with `setCloneSubmodules(false)`, `setNoCheckout(true)`, and `NETWORK_TIMEOUT_SECONDS = 30`.
- **Clone & Fetch Behavior:**
  - **Not shallow:** `cloneRepository` uses `.setCloneAllBranches(true)` without `.setDepth(...)`. Existing workspaces reuse the local clone via `fetchUpdates` with `+refs/heads/*:refs/remotes/origin/*` and `+refs/pull/*/head:refs/remotes/origin/pr/*` (falling back to standard branch refspecs if `pull/*` is absent) and `setRemoveDeletedRefs(true)`.
  - **Fork PRs:** Because `refs/pull/*/head` is fetched, commits from GitHub fork PRs are retrievable whenever the PR head ref is still active on GitHub.
  - **Force-pushed / missing objects:** `GitRevisionResolver.ensureCommitAvailable` verifies exact 40-char hex SHAs via `RevWalk.parseCommit(ObjectId)`. If missing locally, it triggers one `fetchUpdates`; if still absent (e.g. a superseded force-pushed commit garbage-collected or unreachable from fetched refs), it fails closed with `FailureKind.REVISION_NOT_FOUND` (`isRetryable() == false` -> terminal `FAILED` job).
  - **Corrupted workspaces:** `RepositoryWorkspaceManager.acquireWorkspace` catches `CORRUPTED_WORKSPACE` on fetch, deletes the directory via `WorkspacePathGuard.deleteRecursivelyWithinRoot`, and cleanly re-clones.

### 2.2 Diff Readiness Matrix

| Capability | Current Status | JGit / Architecture Feasibility & Gaps |
|---|---|---|
| Resolve & fetch `base_sha` and `head_sha` | **IMPLEMENTED** | `RepositoryIngestionService` already runs `lease.ensureRevisionAvailable(baseSha)` and `lease.checkoutExactRevision(headSha)`. |
| Compare two exact commit trees | **NOT IMPLEMENTED** (JGit ready) | `GitRepositoryClient` has no diff APIs. JGit `7.8.0` supports in-process object-DB tree comparison (`RevWalk` -> `CanonicalTreeParser` -> `TreeWalk` / `DiffFormatter` with `DisabledOutputStream` or bounded byte buffer + `HistogramDiff`) **without changing working-tree `HEAD`**. |
| Three-dot (`merge-base..head`) vs two-dot (`base..head`) | **NOT IMPLEMENTED** (Critical requirement) | GitHub webhook `pull_request.base.sha` is the target branch tip when the event fired, not necessarily the PR's fork point (`merge-base`). Diffing `base_sha..head_sha` directly would misclassify newer target-branch commits as reverted by the PR. Phase 3B.1 must compute `RevFilter.MERGE_BASE` via JGit `RevWalk` (`effective_base_sha`), falling back cleanly (with explicit strategy metadata) if branches have unrelated histories (`merge_base == null`). |
| Added, modified, deleted files | **NOT IMPLEMENTED** (JGit ready) | Directly emitted by `DiffEntry.ChangeType` (`ADD`, `MODIFY`, `DELETE`). |
| Renamed / copied files | **PARTIALLY SUPPORTED** (Schema + JGit `RenameDetector`) | `V4 pull_request_files` allows `RENAMED` (`previous_path`) but **does not allow `COPIED`**. JGit `RenameDetector` computes renames deterministically from tree blobs, **but defaults/unbounded runs are quadratic on large refactors** and must have explicit rename file limits (`setRenameLimit`). |
| Binary file detection | **NOT IMPLEMENTED** | `V4 pull_request_files` has no `is_binary` column and `change_type` omits `BINARY`. JGit `RawText.isBinary(InputStream)` detects NUL bytes in prefix bytes safely without reading entire huge blobs into memory (`ObjectLoader.openStream()` bounded read). |
| Line-level diffs & no-final-newline | **NOT IMPLEMENTED** | JGit `HistogramDiff` + `RawText` (`RawTextComparator.DEFAULT`) + `DiffFormatter.toFileHeader(entry).toEditList()` produce exact 1-based base/head hunk ranges (`Edit` `BEGIN_A..END_A`, `BEGIN_B..END_B`) and `RawText.isMissingNewlineAtEnd()` metadata accurately. |
| Large diffs, oversized files & AST exclusions | **PARTIAL** | `FileExclusionConfig` (`DEFAULT_MAX_FILE_SIZE_BYTES = 1 MiB`) and `JavaParseLimits` guard indexing/AST only. **Zero diff-specific limits exist** (max changed files, max blob size for text diffing, max hunk/patch bytes, max total patch payload). |

### 2.3 Workspace Locking & Concurrency Safety
- `RepositoryWorkspaceManager` enforces a per-`repositoryId` lock via `FileChannelWorkspaceLockProvider` (`ReentrantLock` + OS `FileChannel.lock()` under `locks/<repoId>.lock`) plus global `Semaphore(maxConcurrentOperations)`.
- While `PrWorkspaceLease` is held, no other job or worker process sharing the filesystem can fetch, checkout, clean, or delete that repository's workspace.
- **Implication for Phase 3B:** JGit tree diffing (`RevWalk` / `DiffFormatter`) reads immutable Git objects by SHA without modifying the working directory, so diffing can run **inside `PrWorkspaceLease` right alongside `headSha` checkout** — and when `effective_base_sha` also requires AST/symbol indexing (if not already `READY`), the worker can either check out `effective_base_sha` inside the same `PrWorkspaceLease` before/after `head_sha` (serialized safely under the lock) or use per-job worktrees in a later optimization.

---

## 3. Semantic Symbol Identity & Mapping Readiness Audit

Inspected `JavaAstParser.java`, `TreeSitterJavaVisitor.java`, `AstToSemanticSymbolMapper.java`, `JavaSymbolIdentityGenerator.java`, `SemanticSymbol.java`, `WorkerSymbolPersistenceRepository.java`, `V2`, `V6`, and `V7`.

### 3.1 Current `quill-java-sym-v1` Identity Scheme (**IMPLEMENTED**)
`JavaSymbolIdentityGenerator` computes line-independent keys using `IDENTITY_VERSION = "quill-java-sym-v1"`:
- Types (`CLASS`, `INTERFACE`, `ENUM`, `RECORD`, `ANNOTATION`): `java:v1:<KIND>:<package>.<Outer>.<Nested>`
- Fields: `java:v1:FIELD:<ownerQualifiedName>#<fieldName>`
- Constructors (including compact record constructors): `java:v1:CONSTRUCTOR:<ownerQualifiedName>#<init>(<normalizedParamTypes>)`
- Methods & annotation elements: `java:v1:METHOD:<ownerQualifiedName>#<methodName>(<normalizedParamTypes>)`

V6 `symbols` persists rich declaration metadata: `symbol_key`, `identity_version`, `canonical_signature`, `modifiers TEXT[]`, `annotations TEXT[]`, `type_parameters TEXT[]`, `return_type`, `extends_types TEXT[]`, `implements_types TEXT[]`, `throws_types TEXT[]`, `start_line`, `end_line`, `start_byte`, `end_byte`, `visibility`, `parent_symbol_id`, and `extraction_status`.

### 3.2 Change-Mapping Capabilities & Verified `java:v1` Limitations

| Change Scenario | Deterministic Behavior Under Current Code | Verified Limitation / Phase 3B Handling Required |
|---|---|---|
| **Added / deleted top-level or nested type, field, constructor, overloaded method** | Present only in `head_version` (`ADDED`) or only in `base_version` (`DELETED`); distinguishable by exact `symbol_key`. | Works deterministically when AST parses cleanly; must check `files.indexability` / `extraction_status` so parse failures (`SKIPPED_*`, `PARSED_WITH_ERRORS`) do not masquerade as symbol deletions! |
| **Method/constructor body edit (same signature)** | Same `symbol_key` in both versions; changed hunk line ranges `[headStart..headEnd]` overlap `[sym.start_line..sym.end_line]`. | **Span caveat:** `sym.start_line..sym.end_line` spans the *entire* declaration node (modifiers/annotations/signature + body), and class spans wrap all inner members. Mapping must match the **innermost enclosing symbol(s)** overlapping edited lines! |
| **Return type, visibility, modifiers, annotations, `throws`, `extends`, `implements`, type parameters** | Same `symbol_key` in both `base` and `head`! Direct field-by-field diff on V6 `symbols` metadata detects every contract change deterministically. | **Two gaps found:** (1) V6 does **not** store `type_parameters` constraints normalized or parameter *names* separately (`canonical_signature` only stores method name, type params, return type, param types, throws — parameter names are in AST `ExtractedParameter` but dropped before DB persistence); (2) Type-use annotations inside parameter types (e.g. `@NotNull String`) appear inside `formal_parameter` `type` node text, changing `symbol_key`! |
| **Method rename or parameter type/arity change** | Produces `baseOnlyKey` (`DELETED`) + `headOnlyKey` (`ADDED`) because method name and syntactically normalized parameter types are baked into `symbol_key`. | **Must NOT change `java:v1` identity.** Unmatched deleted + added symbols within the same enclosing file/type must be evaluated by a separate, explicit **heuristic pairing stage** (e.g. identical body/line proximity + same return type + high token similarity -> `RENAMED` or `SIGNATURE_CHANGED` with `confidence < 1.0` and explicit uncertainty) rather than silently aliasing IDs. |
| **Syntactic vs resolved type names in `symbol_key`** | `normalizeType` preserves source text (`String` vs `java.lang.String`, `List<T>` vs `java.util.List<T>`). | Changing an `import` or switching `String` -> `java.lang.String` alters `symbol_key` even if the JVM signature is unchanged, and changing an `import` without editing a method signature leaves `symbol_key` identical even when the resolved parameter type changed! |
| **Unextracted constructs (anonymous classes, local classes, static/instance initializers, enum constants, package/import lines)** | `TreeSitterJavaVisitor` skips `object_creation_expression` bodies, local types inside method blocks, `static_initializer` / `block` initializers, and `enum_constant` nodes. | Line changes in anonymous/local classes map to the enclosing `METHOD`; static initializers & field-initializer/class-header edits map to enclosing `CLASS`; `package` / `import` edits map to `FILE_LEVEL` (`symbol_id = NULL`). |
| **Duplicate `symbol_key` across files in one version** | `AstToSemanticSymbolMapper` deduplicates intra-file only; `WorkerSymbolPersistenceRepository` uses `ON CONFLICT (repository_version_id, symbol_key) DO UPDATE` globally per version. | Two files defining the exact same FQN in one snapshot overwrite each other's `symbols.id` during ingestion — rare in valid single-module Java, possible in multi-module duplicate packages/test fixtures. |

---

## 4. PR & Repository Version Consistency Audit

Inspected `WorkerFileInventoryRepository.java`, `GitHubIntegrationService.java`, `RepositoryIndexingOrchestrator.java`, `PullRequestReadJdbcRepository.java`, `V2`, `V4`, and `V5`.

### 4.1 Critical Findings on Snapshot State & Concurrency

1. **Snapshot Downgrade / Race Bug in `WorkerFileInventoryRepository.resolveOrCreateRepositoryVersion` (GAP — MUST FIX IN 3B):**
   ```sql
   INSERT INTO repository_versions (repository_id, commit_sha, index_status, indexed_at)
   VALUES (?, ?, 'INDEXING', NULL)
   ON CONFLICT (repository_id, commit_sha) DO UPDATE
   SET index_status = 'INDEXING',
       indexed_at = NULL
   RETURNING id
   ```
   - **Defect:** `repository_versions` is keyed by `UNIQUE(repository_id, commit_sha)`. If commit `C` was already `READY` (indexed by `INDEX_REPOSITORY` or an earlier PR), a subsequent `ANALYZE_PR` job sharing `commit_sha = C` (as `head_sha` or future `base_sha`) **resets `index_status` back to `'INDEXING'` and wipes `indexed_at`**, forcing full re-extraction and re-resolution! If that second job fails (`WorkerJobExecutor.markLinkedRepositoryVersionFailed`), the previously valid `READY` version is downgraded to `'FAILED'`!
   - **Required Guarantee:** When a `repository_versions` row already has `index_status = 'READY'` (and all expected schema/extractor invariants hold), Phase 3B workers must **reuse** that immutable snapshot read-only (under version-read or workspace checks) without resetting its status or deleting its `files`/`symbols`/`symbol_references`. Only `PENDING`, `FAILED`, `PARTIAL`, or uncreated versions should transition through `INDEXING` (under serialized per-version coordination).

2. **Missing Base-Version Snapshots (`base_repository_version_id`):**
   - Currently `ANALYZE_PR` links `analysis_jobs.repository_version_id` strictly to `head_sha` and never persists a `repository_versions` row for `base_sha` / `effective_base_sha`.
   - `V5 review_findings` already anticipates dual-version provenance: `analyzed_repository_version_id` binds findings to the analyzed head snapshot while `finding_evidence.evidence_repository_version_id` can reference either base or head `repository_versions`!
   - Phase 3B change sets require explicit FKs to **both** `base_repository_version_id` (for `effective_base_sha`) and `head_repository_version_id` (for `head_sha`), reusing existing `READY` snapshots whenever `effective_base_sha` (e.g., `main` tip already indexed by `INDEX_REPOSITORY`) is already persisted!

3. **PR Revision Isolation & Retry Safety:**
   - `pull_request_revisions` is immutable on `(pull_request_id, base_sha, head_sha)`.
   - When a PR is updated (push / rebase), a new `pull_request_revisions` row is created and `pull_requests.latest_revision_id` moves forward. Any change set, file diff, symbol change, or contract change keyed to `pull_request_revision_id` (and carrying `analysis_job_id` provenance) **cannot bleed onto newer or older PR heads**.
   - `PullRequestReadJdbcRepository` already joins `pull_requests.latest_revision_id` and filters jobs/findings by `pull_request_revision_id`.
   - If an `ANALYZE_PR` job retries (worker crash/lease expiration) on the *same* `pull_request_revision_id`, all Phase 3B persistence steps must run idempotently (upsert change set by `pull_request_revision_id` / replace child rows atomically inside a transaction after diff/AST work completes, updating `analysis_job_id` to the winning job).

---

## 5. Proposed Change Intelligence Data Model (Minimal PostgreSQL Schema)

All entities live in PostgreSQL (`V8+` in future Phase 3B milestones) with composite `(id, repository_id)` / `(id, repository_version_id)` foreign keys matching V1–V7 isolation rules. No Neo4j, no Kafka, no fabricated AST data.

### 5.1 Entity Relationship Overview

```text
pull_request_revisions (V4)
    └── 1:1 ──> pull_request_change_sets
                    ├── base_repository_version_id ──> repository_versions (effective_base_sha)
                    ├── head_repository_version_id ──> repository_versions (head_sha)
                    ├── 1:N ──> pull_request_files (V4 extended in V8)
                    │               └── 1:N ──> pull_request_file_hunks
                    └── 1:N ──> pull_request_symbol_changes
                                    ├── base_symbol_id ──> symbols(id, base_repository_version_id)
                                    ├── head_symbol_id ──> symbols(id, head_repository_version_id)
                                    └── 1:N ──> pull_request_contract_changes
```

### 5.2 Table Specifications

1. **`pull_request_change_sets` (New)**
   - `id UUID PK`
   - `repository_id UUID NOT NULL`, `pull_request_revision_id UUID NOT NULL UNIQUE` (composite FK `(pull_request_revision_id, repository_id)` -> `pull_request_revisions ON DELETE CASCADE`)
   - `analysis_job_id UUID NOT NULL` (composite FK `(analysis_job_id, pull_request_revision_id)` -> `analysis_jobs ON DELETE CASCADE`)
   - `base_sha VARCHAR(40) NOT NULL`, `head_sha VARCHAR(40) NOT NULL`, `effective_base_sha VARCHAR(40) NOT NULL`
   - `diff_strategy VARCHAR(32) NOT NULL CHECK (diff_strategy IN ('THREE_DOT_MERGE_BASE', 'TWO_DOT_DIRECT'))`
   - `diff_identity VARCHAR(64) NOT NULL` (deterministic SHA-256 over `effective_base_sha`, `head_sha`, and sorted changed-file blob IDs/statuses)
   - `base_repository_version_id UUID NULL`, `head_repository_version_id UUID NULL` (composite FKs `(..., repository_id)` -> `repository_versions ON DELETE RESTRICT`)
   - `status VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'DIFFING', 'INDEXING', 'MAPPED', 'COMPLETED', 'PARTIAL', 'FAILED'))`
   - Provenance versions: `parser_version VARCHAR(64) NOT NULL`, `symbol_identity_version VARCHAR(32) NOT NULL`, `mapping_algorithm_version VARCHAR(32) NOT NULL`
   - Bounds/metrics: `files_changed_count INTEGER NOT NULL`, `truncated BOOLEAN NOT NULL DEFAULT false`, `truncation_reason TEXT NULL`, `error_message TEXT NULL`
   - Timestamps: `created_at`, `completed_at`
   - Composite unique `uq_pr_change_sets_id_repo UNIQUE (id, repository_id)`.

2. **`pull_request_files` (Existing V4, Extended in V8)**
   - Retain existing columns (`id`, `pull_request_revision_id`, `file_path`, `previous_path`, `change_type`, `additions`, `deletions`, `patch`, `created_at`, `uq_pr_files_revision_path`).
   - Add:
     - `change_set_id UUID NOT NULL REFERENCES pull_request_change_sets (id) ON DELETE CASCADE`
     - Expand `change_type` CHECK to `('ADDED', 'MODIFIED', 'DELETED', 'RENAMED', 'COPIED', 'BINARY', 'TYPE_CHANGE')`
     - `is_binary BOOLEAN NOT NULL DEFAULT false`
     - `is_unsupported BOOLEAN NOT NULL DEFAULT false`
     - `unsupported_reason VARCHAR(64) NULL` (e.g., `OVERSIZED_BLOB`, `PATCH_TRUNCATED`, `SYMLINK`, `GITLINK`)
     - `language VARCHAR(64) NULL`
     - `base_blob_sha VARCHAR(40) NULL`, `head_blob_sha VARCHAR(40) NULL`
     - `hunks_truncated BOOLEAN NOT NULL DEFAULT false`
   - Note on `patch`: keep `patch` nullable and strictly bounded (truncated/omitted above per-file/PR patch byte caps or for binary/excluded files so private source payloads are never stored unboundedly).

3. **`pull_request_file_hunks` (New — Normalized Line Ranges)**
   - `id UUID PK`
   - `pull_request_file_id UUID NOT NULL REFERENCES pull_request_files (id) ON DELETE CASCADE`
   - `hunk_index INTEGER NOT NULL CHECK (hunk_index >= 0)`
   - `base_start_line INTEGER NOT NULL CHECK (base_start_line >= 0)` (0 when pure insertion at start)
   - `base_line_count INTEGER NOT NULL CHECK (base_line_count >= 0)`
   - `head_start_line INTEGER NOT NULL CHECK (head_start_line >= 0)`
   - `head_line_count INTEGER NOT NULL CHECK (head_line_count >= 0)`
   - `base_missing_eof_newline BOOLEAN NOT NULL DEFAULT false`
   - `head_missing_eof_newline BOOLEAN NOT NULL DEFAULT false`
   - `context_header TEXT NULL`
   - `CONSTRAINT uq_pr_file_hunks_order UNIQUE (pull_request_file_id, hunk_index)`

4. **`pull_request_symbol_changes` (New)**
   - `id UUID PK`
   - `change_set_id UUID NOT NULL`, `repository_id UUID NOT NULL` (composite FK `(change_set_id, repository_id)` -> `pull_request_change_sets ON DELETE CASCADE`)
   - `pull_request_file_id UUID NULL REFERENCES pull_request_files (id) ON DELETE CASCADE`
   - `base_repository_version_id UUID NULL`, `head_repository_version_id UUID NULL`
   - `base_symbol_id UUID NULL` (composite FK `(base_symbol_id, base_repository_version_id)` -> `symbols(id, repository_version_id) ON DELETE SET NULL`)
   - `head_symbol_id UUID NULL` (composite FK `(head_symbol_id, head_repository_version_id)` -> `symbols(id, repository_version_id) ON DELETE SET NULL`)
   - `symbol_key TEXT NULL` (primary deterministic `symbol_key`; nullable only for unattributed file-level/initializer changes)
   - `symbol_kind VARCHAR(32) NOT NULL`
   - `change_classification VARCHAR(32) NOT NULL CHECK (change_classification IN ('ADDED', 'DELETED', 'MODIFIED_BODY', 'MODIFIED_CONTRACT', 'RENAMED', 'MOVED', 'SIGNATURE_CHANGED', 'FILE_LEVEL_UNATTRIBUTED'))`
   - **Deterministic vs Inferred Distinction:**
     - `mapping_provenance VARCHAR(32) NOT NULL CHECK (mapping_provenance IN ('EXACT_SYMBOL_KEY', 'LINE_SPAN_OVERLAP', 'HEURISTIC_RENAME', 'HEURISTIC_SIGNATURE_CHANGE', 'UNATTRIBUTED_FILE_LEVEL'))`
     - `is_inferred BOOLEAN NOT NULL DEFAULT false` (`false` ONLY for deterministic `EXACT_SYMBOL_KEY` / `LINE_SPAN_OVERLAP` / `UNATTRIBUTED_FILE_LEVEL`; `true` whenever `HEURISTIC_*` pairs two distinct `symbol_key`s!)
     - `mapping_confidence REAL NOT NULL CHECK (mapping_confidence > 0.0 AND mapping_confidence <= 1.0)`
     - `uncertainty_reason VARCHAR(64) NULL` (e.g., `MULTIPLE_RENAMED_CANDIDATES`, `PARSE_WITH_ERRORS`, `EXCLUDED_FILE`)
   - Side spans: `base_file_path TEXT NULL`, `base_start_line INTEGER NULL`, `base_end_line INTEGER NULL`, `head_file_path TEXT NULL`, `head_start_line INTEGER NULL`, `head_end_line INTEGER NULL`
   - Provenance metadata: `source_commit_sha VARCHAR(40) NOT NULL`, `parser_version VARCHAR(64) NOT NULL`, `symbol_identity_version VARCHAR(32) NOT NULL`, `mapping_algorithm_version VARCHAR(32) NOT NULL`

5. **`pull_request_contract_changes` (New)**
   - `id UUID PK`
   - `symbol_change_id UUID NOT NULL REFERENCES pull_request_symbol_changes (id) ON DELETE CASCADE`
   - `change_set_id UUID NOT NULL REFERENCES pull_request_change_sets (id) ON DELETE CASCADE`
   - `contract_category VARCHAR(32) NOT NULL CHECK (contract_category IN ('SIGNATURE', 'PARAMETER', 'RETURN_TYPE', 'VISIBILITY', 'MODIFIER', 'ANNOTATION', 'TYPE_PARAMETER', 'EXTENDS', 'IMPLEMENTS', 'THROWS'))`
   - `change_action VARCHAR(16) NOT NULL CHECK (change_action IN ('ADDED', 'REMOVED', 'MODIFIED'))`
   - `compatibility_impact VARCHAR(24) NOT NULL CHECK (compatibility_impact IN ('LIKELY_BREAKING', 'POSSIBLY_BREAKING', 'NON_BREAKING', 'UNKNOWN'))`
   - `before_value TEXT NULL`, `after_value TEXT NULL`, `detail TEXT NOT NULL`

---

## 6. Proposed Worker Processing Pipeline (`ANALYZE_PR`)

Replacing `AnalyzePrPlaceholderHandler` in incremental milestones (`3B.1`–`3B.4`):

1. **Webhook & PR Revision Snapshot (Existing):** `GitHubWebhookService` records idempotent delivery, resolves/creates `pull_request_revisions(base_sha, head_sha)`, supersedes `PENDING` jobs for older revisions, and enqueues `ANALYZE_PR`.
2. **Job Claim & Lease Heartbeat (Existing):** `WorkerJobExecutor` claims the job via `FOR UPDATE SKIP LOCKED`, starts heartbeat lease renewal, and links a `BatchCancellationToken`.
3. **Workspace Acquisition & Exact Commit Resolution (Existing + `merge-base`):**
   - `RepositoryIngestionService.acquireForPullRequestJob` acquires `PrWorkspaceLease` (per-repo OS + JVM lock).
   - Verifies `base_sha` and `head_sha` exist (`ensureRevisionAvailable`).
   - Computes `effective_base_sha = mergeBase(base_sha, head_sha)` in `JGitRepositoryClient` (pure object-DB `RevWalk`, no checkout needed), falling back to `base_sha` (`TWO_DOT_DIRECT`) if disconnected.
4. **Bounded Git Diff Generation (Phase 3B.1 — In-Memory Object DB):**
   - Walk trees `effective_base_sha` vs `head_sha` using JGit `TreeWalk` + bounded `RenameDetector` + `HistogramDiff`.
   - Enforce per-PR limits (max changed files, max blob size, max hunk/patch bytes, skip `RawText.isBinary` content).
   - Compute deterministic `diff_identity` hash.
5. **Base & Head Snapshot Reuse or Extraction (Phase 3B.1/3B.2):**
   - Check if `repository_versions(repository_id, effective_base_sha)` is already `READY`; if **not** `READY`, checkout `effective_base_sha` under the active `PrWorkspaceLease` and run `RepositoryIndexingOrchestrator` for `effective_base_sha`.
   - Check if `repository_versions(repository_id, head_sha)` is already `READY`; if **not** `READY`, checkout `head_sha` and run `RepositoryIndexingOrchestrator` for `head_sha`.
   - Link `analysis_jobs.repository_version_id` to `head_repository_version_id`.
   - **Never downgrade a `READY` version back to `INDEXING`.**
6. **Changed-File & Hunk Persistence (Phase 3B.1):**
   - Upsert `pull_request_change_sets` keyed on `pull_request_revision_id` (updating `analysis_job_id`, `diff_identity`, `status = 'DIFFING'`), and transactionally replace `pull_request_files` + `pull_request_file_hunks` for that `change_set_id`.
7. **Line-to-Symbol Mapping & Declaration Classification (Phase 3B.2):**
   - Query `symbols` for `base_repository_version_id` and `head_repository_version_id` limited to the changed files (avoiding loading the whole repo when only 5 files changed).
   - Match symbols deterministically by `symbol_key`, then match edited hunk intervals `[startLine..startLine+count-1]` to innermost containing symbols (`LINE_SPAN_OVERLAP`).
   - Run bounded heuristic pairing (`HEURISTIC_RENAME` / `HEURISTIC_SIGNATURE_CHANGE`) ONLY on unmatched `(DELETED, ADDED)` pairs within related files/enclosing types, marking `is_inferred = true` and `mapping_confidence < 1.0`.
   - Emit `FILE_LEVEL_UNATTRIBUTED` records for hunk lines outside any symbol (imports, package declarations, static initializers) and mark excluded/unparsed Java files honestly.
8. **Contract Comparison (Phase 3B.3):**
   - For every matched symbol pair `(baseSymbol, headSymbol)` (deterministic or inferred), compare V6 metadata (`return_type`, `visibility`, `modifiers`, `annotations`, `type_parameters`, `extends_types`, `implements_types`, `throws_types`, `canonical_signature`, normalized parameter lists) and emit `pull_request_contract_changes`.
9. **Atomic Completion, Cancellation & Retry Recovery (Phase 3B.4):**
   - Check `BatchCancellationToken` before writing final persistence state.
   - Persist `pull_request_symbol_changes` + `pull_request_contract_changes` inside one transaction per `change_set_id` (replacing prior attempt rows for idempotent retry) and mark `pull_request_change_sets.status = 'COMPLETED'` (or `'PARTIAL'` if AST/diff limits were hit).
   - If lease is lost mid-flight, abort before persisting completion; a retry re-runs cleanly, reusing already-`READY` `base`/`head` `repository_versions` and replacing change-set children atomically.
   - If PR head changes while a job runs, `pull_request_revisions` isolates the stale job to the old `revision_id` and `pull_requests.latest_revision_id` points strictly to the newest revision.

---

## 7. Security & Resource Boundaries

| Risk / Control Area | Existing Protection | Phase 3B Required Hardening |
|---|---|---|
| **GitHub credentials** | RS256 installation tokens scoped by `hostScopedCredentialsProvider` to `expectedRemoteUri`; never logged or placed in remote URLs. | Preserve host scoping; diffing is purely local object-DB once commits are fetched. |
| **Repo & installation isolation** | `GitHubWebhookService` requires `ACTIVE` installation + `ACTIVE` repo + matching `installation_id`; SQL composite FKs isolate all entities by `(id, repository_id)` and `(id, repository_version_id)`. | Enforce composite `(change_set_id, repository_id)` and `(symbol_id, *_repository_version_id)` FKs; read APIs must exclude `PENDING_DELETE` repos and verify `pull_request_id` ownership. |
| **Workspace locking** | `FileChannelWorkspaceLockProvider` + `Semaphore` hold exclusive lock for `PrWorkspaceLease` lifetime. | Keep `base` + `head` tree diff and any missing `base`/`head` AST checkout inside one `PrWorkspaceLease`; check cancellation before expensive diff/AST steps. |
| **Path traversal & symlinks** | `WorkspacePathGuard` enforces containment; `RepositoryFileScanner` ignores symlinks (`SYMLINK_OUTSIDE_WORKSPACE`). | JGit `TreeEntry` file mode check (`FileMode.SYMLINK` / `FileMode.GITLINK`): classify as `TYPE_CHANGE` / `is_unsupported = true`, never follow symlink targets or resolve submodules. Validate normalized repo-relative paths (`..` / null bytes rejected). |
| **Diff / file / CPU / memory limits** | Indexing caps files at `1 MiB` (`FileExclusionConfig`); Tree-sitter bounds bytes, depth, declarations, and wall-clock time (`JavaParseLimits`). | **New required diff limits (`DiffLimits`):** cap changed files per PR (e.g., `1,000`), `RenameDetector` threshold (e.g., `250` add/delete pairs -> disable rename detection above cap and mark `truncated`/`uncertainty`), single blob size for text diff (`1 MiB`), per-file patch excerpt cap (`32 KiB`), total PR patch bytes (`2 MiB`), binary sniffing prefix (`8 KiB`). |
| **Malformed / adversarial content** | `TreeSitterJavaVisitor` caps traversal depth/declarations; `BatchFileOutcome.PARSED_WITH_ERRORS` isolates syntax errors. | Treat non-UTF-8 / malformed line endings without failing the whole PR; fail individual file diffs as `is_unsupported = true` with diagnostic code rather than crashing the PR job. |
| **Force-push & missing objects** | `REVISION_NOT_FOUND` is marked non-retryable in `RepositoryIngestionException`. | Mark `pull_request_change_sets.status = 'FAILED'` with sanitized message (`Commit no longer reachable; likely force-pushed`) and avoid infinite retries. |
| **Private source code exposure** | Webhook metadata drops raw diff/source; explorer `/files` does not expose source bodies. | Do **not** return unbounded `patch` text or private code excerpts on public/list APIs; keep `patch` optional/truncated inside worker-only or strictly gated authenticated PR endpoints when auth is implemented. |
| **Workspace cleanup & retention** | `RepositoryWorkspaceManager.cleanupWorkspace` / `cleanupAbandonedWorkspaces` skips `IN_USE` locked directories. | `ON DELETE CASCADE` from `pull_request_revisions` cleans up change sets/files/hunks/symbol changes/contract changes when repositories/PRs are purged. |

---

## 8. Milestone-by-Milestone Implementation Plan

### Phase 3B.1 — PR Diff Ingestion
- **Scope:** Compute exact three-dot `merge_base..head` (with two-dot fallback) Git diffs in JGit under `PrWorkspaceLease`; fix `resolveOrCreateRepositoryVersion` so `READY` versions are reused instead of reset to `INDEXING`; create bounded `DiffLimits`, `GitDiffResult` models, and persist `pull_request_change_sets`, `pull_request_files`, and `pull_request_file_hunks`.
- **Modules & Classes:**
  - `engines/code-indexer`: `GitRepositoryClient` + `JGitRepositoryClient` (`resolveMergeBase`, `computeTreeDiff`), `GitDiffResult`, `ChangedFileDiff`, `DiffHunk`, `DiffLimits`.
  - `apps/backend`: `V8__pr_change_sets_and_diff_hunks.sql` migration + read DTO updates if needed.
  - `apps/workers`: fix `WorkerFileInventoryRepository.resolveOrCreateRepositoryVersion`, add `WorkerChangeIntelligenceRepository`, `PrDiffIngestionService`.
- **Tests:** JGit diff tests (add, modify, delete, rename, binary, no-final-newline, three-dot merge-base divergence, symlink/submodule, `RenameDetector` cap, oversized blob); Testcontainers IT verifying idempotent retry and `READY` version non-downgrade.
- **Acceptance Criteria:** `ANALYZE_PR` persists accurate `pull_request_change_sets`, `pull_request_files`, and `pull_request_file_hunks` bounded by `DiffLimits`, never corrupting an existing `READY` snapshot.
- **Risks:** JGit `RenameDetector` OOM on massive PRs (mitigated via strict file-count limit before enabling `RenameDetector`).

### Phase 3B.2 — Changed Symbol Mapping
- **Scope:** Ensure both `effective_base_sha` and `head_sha` have `READY`/`PARTIAL` `repository_versions` (reusing existing `READY` snapshots); map changed hunks to `base` and `head` Java symbols (`EXACT_SYMBOL_KEY`, `LINE_SPAN_OVERLAP`, `FILE_LEVEL_UNATTRIBUTED`, and explicitly flagged bounded `HEURISTIC_RENAME` / `HEURISTIC_SIGNATURE_CHANGE`); persist `pull_request_symbol_changes`.
- **Modules & Classes:**
  - `engines/code-indexer` (or `engines/dependency-graph`): pure-Java `JavaSymbolChangeMapper`, `SymbolChange`, `ChangeClassification`, `MappingProvenance`.
  - `apps/workers`: `WorkerSymbolChangeService`, `WorkerChangeIntelligenceRepository`.
- **Tests:** Unit tests for added/deleted types, overloaded methods (`solve(String)` vs `solve(int[],int,int)`), nested classes, constructors, body-only vs header edits, file-level import/package edits, ambiguous/multiple renamed methods flagged `is_inferred = true`, and parse-error uncertainty.
- **Acceptance Criteria:** Every changed hunk in an indexed Java file maps deterministically to innermost affected symbols or explicit `FILE_LEVEL_UNATTRIBUTED`, and inferred matches never claim `confidence = 1.0`.
- **Risks:** Multi-line declarations where modifiers/annotations shift line numbers across versions (mitigated by `EXACT_SYMBOL_KEY` matching prior to line-overlap attribution).

### Phase 3B.3 — Contract Change Detection
- **Scope:** Compare V6 `symbols` metadata (and AST parameter lists if normalized) across paired `(base_symbol, head_symbol)` rows to classify signature, parameter, return type, visibility, modifier, annotation, type parameter, `extends`, `implements`, and `throws` changes into `pull_request_contract_changes`.
- **Modules & Classes:**
  - `engines/code-indexer`: `JavaContractComparator`, `ContractChange`, `CompatibilityImpact`.
  - `apps/workers`: integration inside `WorkerSymbolChangeService` + persistence into `pull_request_contract_changes`.
- **Tests:** Unit tests covering visibility narrowing (`public -> package-private`), return type change, parameter addition/removal/reordering, checked exception added to `throws`, interface/superclass addition/removal, annotation changes, and body-only edits producing zero contract changes.
- **Acceptance Criteria:** Body-only edits produce `MODIFIED_BODY` with zero spurious contract changes; API signature/visibility/inheritance modifications emit traceable `before_value`/`after_value` contract records.
- **Risks:** Unqualified vs FQN syntactic type representations (e.g. `List<String>` vs `java.util.List<String>` when imports also changed) producing false-positive `PARAMETER_TYPE_CHANGED` — mitigate by flagging syntactic-only comparison or checking Phase 2E resolved type references when available.

### Phase 3B.4 — Version-Aware Change Graph & Read Integration
- **Scope:** Replace `AnalyzePrPlaceholderHandler` cleanly with `AnalyzePrChangeHandler`; transition `pull_request_change_sets.status` reliably (`COMPLETED`/`PARTIAL`/`FAILED`), handle lease loss/cancellation/retry idempotency, and expose read-only PR change-set / changed-files / changed-symbols / contract-changes DTOs in `apps/backend` (`PullRequestReadController`) for Phase 3C impact analysis and UI integration.
- **Modules & Classes:**
  - `apps/workers`: `AnalyzePrChangeHandler`, metrics/logging, end-to-end ITs with simulated PR updates, retries, and force-push failures.
  - `apps/backend`: `PullRequestChangeController` / `PullRequestReadJdbcRepository` extensions.
- **Tests:** Full Testcontainers IT lifecycle: webhook `opened` -> `ANALYZE_PR` -> `synchronize` (new commit) -> verify rev 1 vs rev 2 isolation, contract changes persisted, and API responses schema-validated.
- **Acceptance Criteria:** Complete end-to-end PR Change Intelligence works deterministically from GitHub webhook to persisted PostgreSQL change graph + read APIs with zero flaky state or duplicate records.

---

## 9. Verification & Audit Evidence Summary

All findings above were verified directly from source inspection (zero code/migration edits performed):
- Webhook & PR lifecycle: `apps/backend/src/main/java/dev/quill/backend/webhook/{GitHubWebhookController,GitHubWebhookService}.java`, `PullRequestReadJdbcRepository.java`, `GitHubIntegrationService.java`
- Worker orchestration & persistence: `apps/workers/src/main/java/dev/quill/workers/{execution/{AnalyzePrPlaceholderHandler,IndexRepositoryHandler,RepositoryIndexingOrchestrator,WorkerJobExecutor},discovery/FileDiscoveryService,ingestion/RepositoryIngestionService,persistence/{WorkerJobRepository,WorkerFileInventoryRepository,WorkerSymbolPersistenceRepository,WorkerReferencePersistenceRepository},resolution/WorkerReferenceResolutionService,symbol/PersistingJavaAstChunkConsumer}.java`
- Core engine & Git security: `engines/code-indexer/pom.xml`, `engines/code-indexer/src/main/java/dev/quill/engine/indexer/{git/{GitRepositoryClient,JGitRepositoryClient,RemoteRepositoryValidator,RepositoryIngestionException,WorkspacePathGuard},workspace/{FileChannelWorkspaceLockProvider,GitRevisionResolver,RepositoryWorkspaceManager},discovery/{FileExclusionConfig,RepositoryFileScanner},ast/treesitter/TreeSitterJavaVisitor,symbol/{AstToSemanticSymbolMapper,JavaSymbolIdentityGenerator}}.java`
- Database schema: `apps/backend/src/main/resources/db/migration/V{1,2,3,4,5,6,7}__*.sql`

---

## 10. Architectural Decisions & Unresolved Questions

1. **Three-Dot Merge-Base vs Two-Dot Direct Diff (Decision Recommended):** Default `effective_base_sha = mergeBase(base_sha, head_sha)` (`THREE_DOT_MERGE_BASE`) so parallel commits on `main` do not pollute PR diffs, falling back to `TWO_DOT_DIRECT` only when no common ancestor exists. *(Confirm preference before Phase 3B.1.)*
2. **Base Snapshot Persistence Scope:** When `effective_base_sha` has not been indexed yet by `INDEX_REPOSITORY`, should Phase 3B index the full base repository (unlocking cross-file impact & base-side dependency graph reuse in Phase 3C), or parse only changed files at base? *(Recommended: full `repository_versions` indexing of `effective_base_sha` on first encounter, then reuse `READY` cache across all subsequent PRs branching from that commit — aligns directly with Phase 3C blast-radius comparison.)*
3. **Patch Storage & Privacy Policy:** Decide whether `pull_request_files.patch` should store bounded diff excerpts (e.g., capped at `32 KiB`/file) or be omitted in favor of `pull_request_file_hunks` metadata until user authentication + RBAC (`repository_connections`) are enforced on PR APIs.
4. **PR `edited` Webhook Trigger:** Should title/body-only `pull_request:edited` webhooks skip enqueuing a new `ANALYZE_PR` job when `(base_sha, head_sha)` already has a `COMPLETED` `pull_request_change_sets` record? *(Recommended: skip re-analysis when `base_sha`, `head_sha`, and `base_branch` are unchanged.)*
5. **Test Plan Reference:** Existing 7-module baseline remains untouched (`106` unit tests, `46` integration tests, `0` Checkstyle violations from Phase 3A.1.1; audit-only milestone).
