# Phase 3B.0.1 — Repository Version Immutability & Concurrent Indexing Safety

## 1. Root Cause Resolved

Prior to Phase 3B.0.1, `WorkerFileInventoryRepository.resolveOrCreateRepositoryVersion(...)` reset existing `repository_versions` rows back to `index_status = 'INDEXING'` and `indexed_at = NULL` regardless of whether the target commit was already `READY`, `PARTIAL`, `FAILED`, or actively being indexed by another worker. `IndexRepositoryHandler` likewise unconditionally called `markVersionIndexing(...)` on pre-linked versions.

That allowed:
- An `ANALYZE_PR` or duplicate `INDEX_REPOSITORY` job targeting an already-`READY` commit to clear `indexed_at`, revert status to `INDEXING`, and re-execute file discovery, AST extraction, symbol persistence, and reference resolution.
- Competing workers targeting the same `(repository_id, commit_sha)` to overwrite one another's `files`, `symbols`, `symbol_references`, and `dependency_edges` concurrently.
- Stale workers losing lease ownership or encountering terminal failures to clobber live or completed snapshots.

---

## 2. Lifecycle State Machine

`repository_versions.index_status` transitions follow strict immutability and ownership rules:

```text
  PENDING ──(acquire FOR UPDATE + no live owner)──▶ INDEXING
     ▲                                                  │
     │                                  ┌───────────────┼───────────────┐
     │                                  ▼               ▼               ▼
     │                                READY          PARTIAL         FAILED
     │                             (immutable)     (preserved)     (preserved)
     │                                                  │               │
     └────── requestExplicitReindex (EXPLICIT_RETRY) ───┴───────────────┘
```

### Semantics by State

- **`READY`**:
  - Strictly immutable snapshot for `(repository_id, commit_sha)`.
  - `ReindexMode.NORMAL_REUSE` returns `VersionAcquisitionOutcome.REUSED_READY` (`shouldIndex() == false`), preserves exact `index_status = 'READY'` and `indexed_at`, links `analysis_jobs.repository_version_id` if unset, and exits `IndexRepositoryHandler`, `FileDiscoveryService`, and `RepositoryIndexingOrchestrator` without scanning or rewriting `files`, `symbols`, `symbol_references`, or `dependency_edges`.
  - `markVersionReady`, `markVersionPartial`, `markVersionIndexing`, `markVersionFailed`, `markVersionFailedForTerminalJob`, and `requestExplicitReindex` refuse to modify or downgrade `READY` rows.
- **`INDEXING`**:
  - Checked under `SELECT ... FROM repository_versions ... FOR UPDATE` alongside live `analysis_jobs` (`status = 'RUNNING'` and `lease_expires_at IS NULL OR lease_expires_at >= now()`).
  - If another active `RUNNING` job holds the version, acquisition returns `VersionAcquisitionOutcome.CONCURRENT_INDEXING_IN_PROGRESS` with `activeOwnerJobId`. Both `IndexRepositoryHandler` and `FileDiscoveryService` throw `ConcurrentVersionIndexingException`.
  - `WorkerJobExecutor` catches `ConcurrentVersionIndexingException` and calls `WorkerJobRepository.deferConcurrentJob(jobId, workerId, Duration.ofSeconds(2))`, resetting the competing job to `PENDING` without incrementing consumed attempts (`attempt_count = GREATEST(0, attempt_count - 1)`) and without altering the active worker's `repository_versions` row.
  - If an `INDEXING` row has no live active owner (orphaned after crash/lease expiration), the claiming worker acquires ownership safely and proceeds.
- **`PARTIAL`**:
  - Preserved under `ReindexMode.NORMAL_REUSE` (`VersionAcquisitionOutcome.REUSED_PARTIAL`); downstream consumers reuse the partial index without silently resetting or overwriting it.
  - Reset only via controlled `WorkerFileInventoryRepository.requestExplicitReindex(versionId)` (requires no live active owner).
- **`FAILED`**:
  - Never silently reset or re-run under `ReindexMode.NORMAL_REUSE`; fails immediately with `PermanentJobFailureException` so repeated automatic retries do not mask permanent failures.
  - Reset to `PENDING` only via explicit `requestExplicitReindex(versionId)`.

---

## 3. PostgreSQL Row Locking, Fencing, and Transaction Boundaries

### Coordinated Acquisition (`WorkerFileInventoryRepository`)

1. `acquireOrReuseVersionForIndexing(repositoryId, commitSha, fencing, mode)`:
   - Verifies caller job still holds an active `RUNNING` lease (`assertActiveJobLease`).
   - Inserts `repository_versions (repository_id, commit_sha, index_status = 'PENDING', indexed_at = NULL) ON CONFLICT (repository_id, commit_sha) DO NOTHING`.
   - Acquires a PostgreSQL `SELECT id, index_status, indexed_at FROM repository_versions WHERE repository_id = ? AND commit_sha = ? FOR UPDATE` lock.
   - Evaluates state atomically under that row lock before releasing the transaction.
2. `acquireExistingVersionForIndexing(repositoryVersionId, fencing, mode)`:
   - Used by `IndexRepositoryHandler` prior to cloning/acquiring a Git workspace so reused or concurrently active versions skip Git remote I/O altogether.

### Stale-Worker Fencing

Every persistence boundary enforces `VersionFencingContext(jobId, workerId, attemptCount)`:
- `WorkerFileInventoryRepository.upsertDiscoveredFiles(versionId, files, fencing)`
- `PersistingJavaAstChunkConsumer.accept(context, batchResult, fencing)` -> `WorkerSymbolPersistenceRepository.persistChunkSymbols(..., fencing)`
- `WorkerReferenceResolutionService.resolveAndPersist(..., fencing)` -> `WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges(..., fencing)`
- `WorkerFileInventoryRepository.markVersionReady(versionId, fencing)`
- `WorkerFileInventoryRepository.markVersionPartial(versionId, fencing)`
- `WorkerFileInventoryRepository.markVersionFailedForTerminalJob(versionId, jobId, workerId, attemptCount)`

Inside each `@Transactional` mutation, `assertFencedOwnership` locks the `repository_versions` row (`FOR UPDATE`), rejects any `READY` version, verifies `analysis_jobs` still matches `(id, worker_id, attempt_count, status = 'RUNNING')` with unexpired lease, and rejects if any other unexpired `RUNNING` job owns `repository_version_id`. Violations throw `JobOwnershipLostException`.

### Transaction Boundaries

- `FileDiscoveryService.discoverAndPersist` is intentionally **non-transactional** across filesystem traversal: version acquisition commits in a short transaction first, `RepositoryFileScanner.scan` runs outside DB transactions/locks, and `upsertDiscoveredFiles` commits in its own short fenced `@Transactional`.
- `RepositoryIndexingOrchestrator` continues to run AST extraction outside DB transactions while `PersistingJavaAstChunkConsumer` and `WorkerReferenceResolutionService` wrap only their DB mutations in short fenced `@Transactional` boundaries.

### Schema Limitation Note

- No Flyway migrations (V1–V7) were altered. Ownership fencing relies on `analysis_jobs (id, worker_id, attempt_count, status, lease_expires_at, repository_version_id)` combined with row locks on `repository_versions`. If hypothetical non-job writers outside `analysis_jobs` ever mutate `repository_versions` in a future phase, a dedicated monotonic `fencing_token` column on `repository_versions` should be added via migration.

---

## 4. Files Modified / Added (`apps/workers` Only)

- `apps/workers/src/main/java/dev/quill/workers/execution/ConcurrentVersionIndexingException.java`
- `apps/workers/src/main/java/dev/quill/workers/persistence/WorkerJobRepository.java`
- `apps/workers/src/main/java/dev/quill/workers/discovery/FileDiscoveryResult.java`
- `apps/workers/src/main/java/dev/quill/workers/discovery/FileDiscoveryService.java`
- `apps/workers/src/main/java/dev/quill/workers/persistence/WorkerFileInventoryRepository.java`
- `apps/workers/src/main/java/dev/quill/workers/persistence/WorkerSymbolPersistenceRepository.java`
- `apps/workers/src/main/java/dev/quill/workers/persistence/WorkerReferencePersistenceRepository.java`
- `apps/workers/src/main/java/dev/quill/workers/symbol/PersistingJavaAstChunkConsumer.java`
- `apps/workers/src/main/java/dev/quill/workers/resolution/WorkerReferenceResolutionService.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/IndexRepositoryHandler.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/RepositoryIndexingOrchestrator.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/WorkerJobExecutor.java`
- Unit test updates:
  - `apps/workers/src/test/java/dev/quill/workers/execution/IndexRepositoryHandlerTest.java`
  - `apps/workers/src/test/java/dev/quill/workers/execution/RepositoryIndexingOrchestratorTest.java`
  - `apps/workers/src/test/java/dev/quill/workers/execution/WorkerJobExecutorTest.java`
- Integration tests added:
  - `apps/workers/src/test/java/dev/quill/workers/execution/RepositoryVersionImmutabilityIT.java`

---

## 5. Verification Results

Executed full clean multi-module build:

```powershell
.\mvnw.cmd clean verify -T 1C
```

Observed results:
- **Reactor:** 7/7 modules `SUCCESS` (`BUILD SUCCESS`, 53.274 s wall clock)
- **Checkstyle:** 0 violations across all modules
- **Unit tests (Surefire):** 110 run, 0 failures, 0 errors, 0 skipped
  - `quill-code-indexer`: 49
  - `quill-dependency-graph`: 8
  - `quill-hybrid-retrieval`: 2
  - `quill-review-engine`: 2
  - `quill-backend`: 21
  - `quill-workers`: 28
- **Integration tests (Failsafe / PostgreSQL 17 Testcontainers + Redis):** 51 run, 0 failures, 0 errors, 0 skipped
  - `quill-backend`: 26
  - `quill-workers`: 25 (including all 5 integration tests in `RepositoryVersionImmutabilityIT`)
