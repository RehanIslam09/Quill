# Phase 3B.0.1 — Post-Implementation Correctness Audit

## 1. Executive Verdict

**Verdict: PASS WITH GAPS**

The Phase 3B.0.1 implementation eliminates the destructive `repository_versions` reset bug, enforces `READY` immutability across `INDEX_REPOSITORY` and `ANALYZE_PR`, serializes version acquisition under PostgreSQL `FOR UPDATE` row locks, defers concurrent jobs without consuming retry attempts, and protects `PARTIAL` and `FAILED` states from silent overwrites.

However, the audit identified two **HIGH** findings that should be resolved before relying on multi-worker concurrency under tight lease expirations:
1. **Stale-worker write window under `READ COMMITTED`:** `WorkerFileInventoryRepository.assertFencedOwnership` validates `analysis_jobs` via an unlocked `SELECT count(*)`, so if Worker A's lease expires immediately after that `SELECT` and before Worker A commits, Worker B can reclaim the job (`claimNextJob`) while Worker A still commits stale writes.
2. **Integration-test coverage gap for stale symbol/reference persistence:** `RepositoryVersionImmutabilityIT` never tests `WorkerSymbolPersistenceRepository.persistChunkSymbols(..., fencing)` or `WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges(..., fencing)` under stale-worker fencing.

---

## 2. Findings

### CRITICAL
None.

### HIGH

#### H1 — Check-Then-Act Stale-Worker Write Window in `assertFencedOwnership`
- **Location:** `WorkerFileInventoryRepository.assertFencedOwnership` and `WorkerFileInventoryRepository.assertActiveJobLease` (`apps/workers/src/main/java/dev/quill/workers/persistence/WorkerFileInventoryRepository.java`), invoked by `upsertDiscoveredFiles`, `markVersionReady`, `markVersionPartial`, `WorkerSymbolPersistenceRepository.persistChunkSymbols`, and `WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges`.
- **Root Cause:** Under PostgreSQL's default `READ COMMITTED` isolation level, `assertFencedOwnership` acquires `FOR UPDATE` only on `repository_versions`, then calls `assertActiveJobLease(fencing)`, which runs an **unlocked** `SELECT count(*) FROM analysis_jobs WHERE id = ? AND worker_id = ? AND status = 'RUNNING' AND attempt_count = ? AND (lease_expires_at IS NULL OR lease_expires_at >= now())`.
- **Failure Sequence:**
  1. Worker A enters a `@Transactional` persistence method (e.g., `persistChunkSymbols`, `replaceVersionReferencesAndEdges`, `upsertDiscoveredFiles`, `markVersionReady`, or `markVersionPartial`) with its lease valid by a few milliseconds.
  2. `assertActiveJobLease` returns `1` and releases no lock on `analysis_jobs`.
  3. Worker A's lease expires while it executes batch `INSERT`/`DELETE` statements (or pauses on GC before commit).
  4. Worker B calls `WorkerJobRepository.claimNextJob`, which locks only `analysis_jobs` (`FOR UPDATE SKIP LOCKED`), reclaims the job (`attempt_count + 1`, `worker_id = workerB`), and commits.
  5. Worker A finishes its transaction and commits stale `files`, `symbols`, `symbol_references`, `dependency_edges`, or `READY`/`PARTIAL` state.
- **Note on `markVersionFailedForTerminalJob`:** By contrast, `markVersionFailedForTerminalJob` executes a single `UPDATE repository_versions ... WHERE EXISTS (SELECT 1 FROM analysis_jobs aj WHERE aj.id = ? AND aj.worker_id = ? AND aj.attempt_count = ? AND aj.status = 'FAILED')`, and `recordFailure` / `recordPermanentFailure` already transitioned `analysis_jobs.status` to `'FAILED'`, so `claimNextJob` cannot reclaim it.

#### H2 — Missing Integration Test Coverage for Stale Symbol and Reference Persistence
- **Location:** `RepositoryVersionImmutabilityIT.shouldRejectStaleWorkerMutationsAfterLeaseLossOrFreshCompletion` (`apps/workers/src/test/java/dev/quill/workers/execution/RepositoryVersionImmutabilityIT.java`).
- **Gap:** The test verifies `JobOwnershipLostException` only on `WorkerFileInventoryRepository.upsertDiscoveredFiles`, `markVersionPartial`, `markVersionReady`, and `markVersionFailedForTerminalJob`. It never exercises `WorkerSymbolPersistenceRepository.persistChunkSymbols(..., staleFencing)` or `WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges(..., staleFencing)`, nor does it test an actual concurrent lease-expiration + reclaim race.

### MEDIUM

#### M1 — `ANALYZE_PR` Clones/Fetches Git Workspace Before Detecting Concurrent Indexing
- **Location:** `AnalyzePrPlaceholderHandler.execute` (`apps/workers/src/main/java/dev/quill/workers/execution/AnalyzePrPlaceholderHandler.java`) -> `RepositoryIngestionService.acquireForPullRequestJob` -> `RepositoryIndexingOrchestrator.indexWorkspace` -> `FileDiscoveryService.discoverAndPersist`.
- **Behavior:** Unlike `IndexRepositoryHandler`, which calls `acquireExistingVersionForIndexing` *before* `acquireForRepositoryIndexJob`, `AnalyzePrPlaceholderHandler` acquires the `PrWorkspaceLease` (cloning/fetching the remote repo and checking out base + head SHAs) *before* `FileDiscoveryService` calls `acquireOrReuseVersionForIndexing`.
- **Impact:** When two `ANALYZE_PR` jobs target the same unindexed commit SHA, the competing job performs full Git workspace acquisition before throwing `ConcurrentVersionIndexingException` and deferring with a fixed 2-second delay (`Duration.ofSeconds(2)`). Repeated 2-second deferrals while a large repository is indexing will repeatedly fetch/checkout the workspace.

#### M2 — `requestExplicitReindex` Has No Production Caller and Incomplete Branch Coverage
- **Location:** `WorkerFileInventoryRepository.requestExplicitReindex` (`apps/workers/src/main/java/dev/quill/workers/persistence/WorkerFileInventoryRepository.java`).
- **Gap:** `requestExplicitReindex(versionId)` is implemented and tested for `FAILED -> PENDING` and `READY` rejection, but:
  - No worker or backend service/endpoint currently invokes it, so `PARTIAL` and `FAILED` recovery is not yet wired end-to-end.
  - `RepositoryVersionImmutabilityIT.shouldProtectPartialAndFailedVersionsUntilExplicitReindex` does not test `requestExplicitReindex` on a `PARTIAL` version or verify that `requestExplicitReindex` rejects an actively `RUNNING` owner (`IllegalStateException`).

#### M3 — Unbounded Deferrals Without Jitter or Delay Assertion in Tests
- **Location:** `WorkerJobExecutor.handleConcurrentDeferral` (`apps/workers/src/main/java/dev/quill/workers/execution/WorkerJobExecutor.java`) and `WorkerJobRepository.deferConcurrentJob`.
- **Behavior:** `deferConcurrentJob` uses a constant `Duration.ofSeconds(2)` delay and decrements `attempt_count` unconditionally. A tight spin loop is prevented (2s floor), but there is no exponential backoff/jitter or deferral cap if an owner holds `INDEXING` for minutes, and `RepositoryVersionImmutabilityIT` does not assert `next_attempt_at > now()`.

### LOW

#### L1 — Un-fenced 2-Arg Overload in `FileDiscoveryService`
- **Location:** `FileDiscoveryService.discoverAndPersist(UUID jobId, PrWorkspaceLease lease)` (`apps/workers/src/main/java/dev/quill/workers/discovery/FileDiscoveryService.java`).
- **Behavior:** Constructs a synthetic `ClaimedWorkerJob` with `workerId = null`, causing `acquireOrReuseVersionForIndexing` to skip `assertActiveJobLease`. Needed by `JavaAstExtractionServiceIT`, and not used by `RepositoryIndexingOrchestrator`, but exposes a public un-fenced entry point in `apps/workers`.

#### L2 — `WorkerReferenceResolutionService.resolveAndPersist` Loads Symbols Before Ownership Check
- **Location:** `WorkerReferenceResolutionService.resolveAndPersist` (`apps/workers/src/main/java/dev/quill/workers/resolution/WorkerReferenceResolutionService.java`).
- **Behavior:** `symbolRepository.loadVersionSymbols` and `resolver.resolveAll` execute before `replaceVersionReferencesAndEdges` checks `assertFencedOwnership`. Mutations remain fenced, though a stale worker whose `cancellationToken` has not yet fired can perform unnecessary in-memory resolution before failing at persistence.

---

## 3. Source & Method Reference Inventory

| Component | Audited Methods | Fencing / Locking Role |
|---|---|---|
| `WorkerFileInventoryRepository` | `acquireOrReuseVersionForIndexing`, `acquireExistingVersionForIndexing`, `requestExplicitReindex`, `upsertDiscoveredFiles`, `assertFencedOwnership`, `assertActiveJobLease`, `findOtherLiveRunningOwner`, `markVersionReady`, `markVersionPartial`, `markVersionFailedForTerminalJob` | `FOR UPDATE` on `repository_versions`; unlocked `SELECT` on `analysis_jobs` (H1) |
| `WorkerJobRepository` | `claimNextJob`, `deferConcurrentJob`, `renewLease`, `markCompleted`, `recordFailure`, `recordPermanentFailure` | `FOR UPDATE SKIP LOCKED` and `WHERE id = ? AND worker_id = ? AND status = 'RUNNING'` on `analysis_jobs` |
| `WorkerSymbolPersistenceRepository` | `persistChunkSymbols(..., VersionFencingContext)` | Calls `inventoryRepository.assertFencedOwnership` at start of `@Transactional` |
| `WorkerReferencePersistenceRepository` | `replaceVersionReferencesAndEdges(..., VersionFencingContext)` | Calls `inventoryRepository.assertFencedOwnership` at start of `@Transactional` |
| `PersistingJavaAstChunkConsumer` | `accept(..., VersionFencingContext)` | Maps AST chunk and passes `VersionFencingContext` to `persistChunkSymbols` |
| `WorkerReferenceResolutionService` | `resolveAndPersist(..., VersionFencingContext)` | Loads symbols, resolves references, passes `VersionFencingContext` to `replaceVersionReferencesAndEdges` |
| `FileDiscoveryService` | `discoverAndPersist(ClaimedWorkerJob, PrWorkspaceLease)`, `discoverAndPersist(UUID, PrWorkspaceLease)` | Non-transactional coordinator: acquires/reuses version first, scans outside TX, persists via fenced `upsertDiscoveredFiles` |
| `IndexRepositoryHandler` | `execute` | Validates context and calls `acquireExistingVersionForIndexing` *before* Git workspace acquisition |
| `RepositoryIndexingOrchestrator` | `indexWorkspace` | Short-circuits on `discoveryResult.reused()`; threads `job.toFencingContext()` to symbols, references, and `READY`/`PARTIAL` transitions |
| `WorkerJobExecutor` | `processNextAvailableJob`, `handleConcurrentDeferral`, `recordPermanentTerminalFailure`, `handleRetryableFailure`, `markLinkedRepositoryVersionFailed` | Catches `ConcurrentVersionIndexingException` -> `deferConcurrentJob`; passes `(job.id(), workerId, job.attemptCount())` to `markVersionFailedForTerminalJob` |

---

## 4. Transaction Boundaries, Version Lifecycle, and Lock Ordering

### Version State Behavior
- **`READY`:** `evaluateAndAcquireLockedVersion` returns `REUSED_READY` (`shouldIndex() == false`), links `analysis_jobs.repository_version_id` if `NULL`, and preserves `indexed_at` and all child rows. `IndexRepositoryHandler`, `FileDiscoveryService`, and `RepositoryIndexingOrchestrator` return without cloning, scanning, or writing. All status-transition `UPDATE`s reject `READY` rows.
- **`INDEXING`:** `evaluateAndAcquireLockedVersion` checks `findOtherLiveRunningOwner(versionId, selfJobId)`. If another `RUNNING` job has `lease_expires_at IS NULL OR lease_expires_at >= now()`, it returns `CONCURRENT_INDEXING_IN_PROGRESS`; `WorkerJobExecutor` defers the competing job to `PENDING` (`attempt_count - 1`, `next_attempt_at = now() + 2s`). If no live owner exists (dead/expired worker), the claiming worker acquires `INDEXING` ownership.
- **`PARTIAL`:** Under `NORMAL_REUSE`, returns `REUSED_PARTIAL` (`shouldIndex() == false`), preserving existing partial rows without silent reset. Only `requestExplicitReindex` resets `PARTIAL -> PENDING`.
- **`FAILED`:** Under `NORMAL_REUSE`, throws `PermanentJobFailureException` immediately without cloning or resetting `FAILED`. Only `requestExplicitReindex` resets `FAILED -> PENDING`.

### Transaction & Lock Ordering
- **Short DB transactions:** `FOR UPDATE` row locks on `repository_versions` are never held across Git cloning, directory walking, or AST parsing. On success, failure, cancellation, or JVM crash, PostgreSQL releases row locks when the short transaction ends, and logical job ownership expires after `leaseDuration` (`300s` default).
- **Deadlock freedom:**
  - `WorkerJobRepository` (`claimNextJob`, `deferConcurrentJob`, `renewLease`, `markCompleted`, `recordFailure`, `recordPermanentFailure`) locks **only** `analysis_jobs` and never accesses `repository_versions`.
  - `WorkerFileInventoryRepository` acquires `FOR UPDATE` on `repository_versions` first and only then updates `analysis_jobs` (`linkJobRepositoryVersion` / `linkJobIfUnlinked`).
  - Because lock acquisition is strictly ordered (`repository_versions -> analysis_jobs`) and `claimNextJob` uses `FOR UPDATE SKIP LOCKED` on `analysis_jobs` alone, no lock-order cycle exists between `repository_versions` and `analysis_jobs`.

---

## 5. Test Coverage Matrix

| Scenario | Test Class / Method | Execution Mode | Assertions / Gaps |
|---|---|---|---|
| `READY` immutability, `indexed_at` preservation, no duplicate files/symbols/refs/edges, `INDEX_REPOSITORY` ↔ `ANALYZE_PR` reuse, distinct SHAs isolated | `RepositoryVersionImmutabilityIT.shouldKeepReadyVersionImmutableAndReuseAcrossIndexAndAnalyzeJobs` | Sequential (`WorkerJobExecutor`) | Asserts `COMPLETED`, `READY`, exact `indexed_at`, `files.id`, `symbols.id`, ref/edge counts, and `v2 != v1`. **Strong coverage.** |
| Concurrent acquisition race & competing job deferral | `RepositoryVersionImmutabilityIT.shouldCoordinateConcurrentAcquisitionsAndDeferCompetingJobWithoutConsumingAttempts` | 2 concurrent threads (`CountDownLatch`) for `acquireOrReuseVersionForIndexing`; sequential `WorkerJobExecutor` for deferral | Asserts `[ACQUIRED_FOR_INDEXING, CONCURRENT_INDEXING_IN_PROGRESS]`, `PENDING`, `attempt_count = 0`, `INDEXING`. **Gap:** does not run 2 concurrent `WorkerJobExecutor` instances or assert `next_attempt_at > now()`. |
| Stale worker rejection after lease expiry / completion | `RepositoryVersionImmutabilityIT.shouldRejectStaleWorkerMutationsAfterLeaseLossOrFreshCompletion` | Sequential DB setup + direct repository calls | Asserts `JobOwnershipLostException` on `upsertDiscoveredFiles`, `markVersionPartial`, `markVersionReady`, and `markVersionFailedForTerminalJob == false`. **Critical test gap (H2):** omits `persistChunkSymbols` and `replaceVersionReferencesAndEdges`, and does not test mid-transaction lease expiry race. |
| Failed new job cannot downgrade `READY` | `RepositoryVersionImmutabilityIT.shouldNeverDowngradeReadyVersionWhenNewJobFails` | Sequential (`WorkerJobExecutor`) | Asserts `FAILED` job leaves `READY` and `indexed_at` intact. **Strong coverage.** |
| `PARTIAL` & `FAILED` protection and explicit reindex | `RepositoryVersionImmutabilityIT.shouldProtectPartialAndFailedVersionsUntilExplicitReindex` | Sequential (`WorkerJobExecutor` + `requestExplicitReindex`) | Asserts `PARTIAL` reuse, `FAILED` fast-fail, `FAILED -> PENDING -> READY`, and `READY` rejection. **Gap:** omits `requestExplicitReindex` on `PARTIAL` and active `RUNNING` owner rejection. |
| Unit tests (reuse skip, deferral metric, fenced failure) | `IndexRepositoryHandlerTest`, `RepositoryIndexingOrchestratorTest`, `WorkerJobExecutorTest` | Mocked unit tests | Verifies reuse short-circuit, `ConcurrentVersionIndexingException` deferral, and `markVersionFailedForTerminalJob` invocation. |

---

## 6. Unresolved Risks & Production Implications

1. **Multi-worker stale write race (from H1):** Under GC pauses or slow batch upserts near `lease_expires_at`, an expired worker that already passed `assertActiveJobLease` can commit stale `files`, `symbols`, `symbol_references`, `dependency_edges`, or `PARTIAL`/`READY` transitions after another worker has reclaimed the job.
2. **Duplicate Git clones for concurrent PR pushes (from M1):** Multiple `ANALYZE_PR` jobs targeting the same commit SHA (e.g., two PRs or rapid re-pushes) will clone/fetch the repository before deferring every 2 seconds until indexing completes.
3. **Orphaned `PARTIAL` / `FAILED` recovery path (from M2):** Without a caller invoking `requestExplicitReindex`, `PARTIAL` and `FAILED` versions remain permanently non-`READY` unless manually reset.

---

## 7. Required Fixes (Prioritized)

1. **[HIGH — H1] Lock `analysis_jobs` inside `assertActiveJobLease` (`WorkerFileInventoryRepository`):**
   - Change `assertActiveJobLease` from an unlocked `SELECT count(*)` to:
     ```sql
     SELECT id
     FROM analysis_jobs
     WHERE id = ?
       AND worker_id = ?
       AND status = 'RUNNING'
       AND attempt_count = ?
       AND (lease_expires_at IS NULL OR lease_expires_at >= now())
     FOR UPDATE
     ```
   - Because `assertFencedOwnership` already locks `repository_versions` `FOR UPDATE` first, locking `analysis_jobs` `FOR UPDATE` second preserves the exact `repository_versions -> analysis_jobs` lock order (deadlock-free) while blocking `claimNextJob` (`FOR UPDATE SKIP LOCKED`) from reclaiming the job until Worker A commits or rolls back.
   - Alternatively (or additionally in a future migration), add a monotonic `fencing_token` column to `repository_versions` and enforce `WHERE id = ? AND fencing_token = ?` on every version mutation.
2. **[HIGH — H2] Expand `RepositoryVersionImmutabilityIT` stale-worker coverage:**
   - Assert `JobOwnershipLostException` on `WorkerSymbolPersistenceRepository.persistChunkSymbols(..., staleFencing)` and `WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges(..., staleFencing)` and verify existing `symbols`, `symbol_references`, and `dependency_edges` are unchanged.
   - Add a deterministic multi-thread / `CountDownLatch` test proving a worker blocked/racing across lease expiration cannot commit after a second worker reclaims the job.
3. **[MEDIUM — M1/M3] Early version check for `ANALYZE_PR` & deferral backoff:**
   - Check `acquireOrReuseVersionForIndexing` (or a read-only `INDEXING`/`READY` pre-check) before `acquireForPullRequestJob` when `head_sha` is already known on the `ANALYZE_PR` job, avoiding wasted Git clones on concurrent deferrals.
   - Add jittered backoff (and optionally `next_attempt_at > now()` assertion in `RepositoryVersionImmutabilityIT`) to `deferConcurrentJob`.
4. **[MEDIUM — M2] Add `PARTIAL` and active-owner tests for `requestExplicitReindex`:**
   - Test `requestExplicitReindex` on a `PARTIAL` version (`PARTIAL -> PENDING -> READY`) and assert `IllegalStateException` when an unexpired `RUNNING` owner holds the version.
