# Phase 3B.0.2 — Worker Fencing Corrections and Concurrency Hardening

## 1. Scope & Resolution of Phase 3B.0.1 Audit Findings

Phase 3B.0.2 implements the corrections identified in `docs/engineering/PHASE_3B_0_1_CORRECTNESS_AUDIT.md`, closing the stale-worker write window under PostgreSQL `READ COMMITTED`, expanding real multi-connection integration-test evidence, moving `ANALYZE_PR` duplicate-work detection ahead of Git workspace cloning, adding bounded jittered deferral backoff, separating unfenced test helpers from production worker execution, and pre-validating worker ownership before in-memory reference resolution.

| Audit ID | Severity | Resolution |
|---|---|---|
| **H1** | HIGH | Locked `analysis_jobs` via `SELECT ... FOR UPDATE` inside `WorkerFileInventoryRepository.assertActiveJobLease` in strict `repository_versions -> analysis_jobs` order, then revalidated lease expiry using `clock_timestamp()`. |
| **H2** | HIGH | Added integration tests in `RepositoryVersionImmutabilityIT` verifying stale-worker rejection for `persistChunkSymbols`, `replaceVersionReferencesAndEdges`, `upsertDiscoveredFiles`, and state transitions, plus a real two-connection PostgreSQL lease-expiry race. |
| **M1** | MEDIUM | Moved `ANALYZE_PR` version acquisition/reuse ahead of Git cloning/fetching in `AnalyzePrPlaceholderHandler` + `RepositoryIngestionService`. |
| **M2** | MEDIUM | Added integration tests in `RepositoryVersionImmutabilityIT` covering `requestExplicitReindex` on `PARTIAL` snapshots and active `RUNNING` owner rejection (`IllegalStateException`). *(Scheduling/endpoint wiring for explicit reindex remains an intentional follow-up outside Phase 3B.0.2.)* |
| **M3** | MEDIUM | Replaced fixed 2-second deferral with `ConcurrentDeferralBackoffStrategy` (bounded exponential backoff + equal jitter) and verified `next_attempt_at` strictly in the future. |
| **L1** | LOW | Enforced non-blank `workerId` across all fenced worker methods, threw `UnsupportedOperationException` on the unfenced `PersistingJavaAstChunkConsumer.accept` override, and replaced `FileDiscoveryService.discoverAndPersist(UUID, PrWorkspaceLease)` with explicit `discoverAndPersistUnfencedForTesting`. |
| **L2** | LOW | Added non-locking pre-flight `WorkerFileInventoryRepository.verifyOwnershipBeforeResolution` inside `WorkerReferenceResolutionService.resolveAndPersist` before loading symbols or resolving references. |
| *Parallel IT Redis key race (discovered during `-T 1C` verification)* | Test infra | Isolated `apps/workers` test Redis queue key onto `quill:jobs:notify:test-workers` in `apps/workers/src/test/resources/application-test.yml`, `IndexRepositoryWorkerIT`, and `PrivateGitHttpAuthenticationIT` so `-T 1C` parallel runs do not delete `apps/backend`'s `quill:jobs:notify:test`. |

---

## 2. Atomic Ownership Fencing, `clock_timestamp()`, and Lock Ordering

### Transaction & Lock-Order Protocol (`WorkerFileInventoryRepository`)

All version-scoped worker mutations execute within a single `@Transactional` boundary:
- `acquireOrReuseVersionForIndexing`
- `acquireExistingVersionForIndexing`
- `upsertDiscoveredFiles(..., VersionFencingContext)`
- `WorkerSymbolPersistenceRepository.persistChunkSymbols(..., VersionFencingContext)`
- `WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges(..., VersionFencingContext)`
- `markVersionReady(..., VersionFencingContext)`
- `markVersionPartial(..., VersionFencingContext)`
- `markVersionFailedForTerminalJob`

Consistent lock order wherever both tables are touched: **`repository_versions` before `analysis_jobs`**:
1. **Lock `repository_versions` first (`FOR UPDATE`):** `lockVersionById` or `lockVersionByRepoAndSha` acquires the exclusive row lock on `repository_versions`. Protected mutation paths immediately reject `READY` rows (`JobOwnershipLostException`).
2. **Lock `analysis_jobs` second (`FOR UPDATE`):** `assertActiveJobLease` runs `SELECT status, worker_id, attempt_count FROM analysis_jobs WHERE id = ? FOR UPDATE` (`lockJobById`) and verifies `status = 'RUNNING'`, matching `worker_id`, and matching `attempt_count`.
3. **Revalidate lease expiry after holding row lock with `clock_timestamp()`:** `assertActiveJobLease` executes a separate query `SELECT (lease_expires_at IS NULL OR lease_expires_at >= clock_timestamp()) FROM analysis_jobs WHERE id = ? AND worker_id = ? AND status = 'RUNNING' AND attempt_count = ?`. Using PostgreSQL `clock_timestamp()` (wall-clock time rather than transaction-start `now()`) prevents stale checks from passing after transaction startup or lock waits.
4. **Reject competing live owners:** `findOtherLiveRunningOwner` checks `lease_expires_at IS NULL OR lease_expires_at >= clock_timestamp()`.

### Interaction with Worker Reclamation (`WorkerJobRepository.claimNextJob`)

- `WorkerJobRepository.claimNextJob` evaluates `(status = 'PENDING' AND next_attempt_at <= clock_timestamp()) OR (status = 'RUNNING' AND lease_expires_at < clock_timestamp())` with **`FOR UPDATE SKIP LOCKED`**, updating `heartbeat_at` and `lease_expires_at` relative to `clock_timestamp()`.
- Because `assertActiveJobLease` holds `FOR UPDATE` on the `analysis_jobs` row until the protected persistence transaction commits or rolls back:
  - If Worker A holds the protected row lock across lease expiry, `claimNextJob` skips that locked row (`Optional.empty()`), preventing simultaneous ownership while Worker A finishes its active transaction.
  - Once Worker A commits (or rolls back), Worker B can reclaim the expired job (`attempt_count` increments).
  - Any subsequent attempt by Worker A (with its stale `workerId` and old `attemptCount`) either sees `clock_timestamp()` expiration or Worker B's incremented `attempt_count` / `worker_id` and fails immediately with `JobOwnershipLostException` before modifying `files`, `symbols`, `symbol_references`, `dependency_edges`, or `repository_versions`.
- Because `WorkerJobRepository` operations touch only `analysis_jobs` and `WorkerFileInventoryRepository` consistently locks `repository_versions -> analysis_jobs`, there is no lock-order cycle between job claiming, version acquisition, and persistence.

---

## 3. Early Duplicate-Work Avoidance, Deferral Backoff, and Boundary Separation

- **Early `ANALYZE_PR` acquisition (`AnalyzePrPlaceholderHandler` + `RepositoryIngestionService`):**
  - `RepositoryIngestionService.requireValidPullRequestContext(job)` resolves PR metadata before workspace cloning.
  - `AnalyzePrPlaceholderHandler` calls `fileInventoryRepository.acquireOrReuseVersionForIndexing(...)` *before* `ingestionService.acquireForPullRequestContext(ctx)`.
  - `READY` and `PARTIAL` snapshots return reused `FileDiscoveryResult` immediately without cloning or fetching Git remotes; `CONCURRENT_INDEXING_IN_PROGRESS` throws `ConcurrentVersionIndexingException` before cloning; cancellation is re-checked before `acquireForPullRequestContext`; ordinary `INDEXING` retryable failure semantics remain intact (`WorkerExecutionIT` retry test preserved).
- **Bounded Jittered Deferral (`ConcurrentDeferralBackoffStrategy` + `WorkerJobRepository.deferConcurrentJob`):**
  - Replaces synchronized 2-second deferrals with per-job bounded exponential backoff (`minDelay = 1000ms`, `baseDelay = 2000ms`, `maxDelay = 30000ms`) and equal jitter `[0.5 * upper, 1.0 * upper]` via an injectable `DoubleSupplier`.
  - Tracks consecutive deferrals in a bounded map (`MAX_TRACKED_JOBS = 10_000`) and resets cleanly on job completion, failure, or ownership loss.
  - `deferConcurrentJob` rolls back `attempt_count = GREATEST(0, attempt_count - 1)`, clears `worker_id` and `lease_expires_at`, and persists `next_attempt_at = clock_timestamp() + (? * interval '1 millisecond')`.
- **Null-worker boundary separation:**
  - `requireValidFencing` rejects `null` fencing, `null` `jobId`, `null`/blank `workerId`, or `attemptCount < 1` with `JobOwnershipLostException` in all fenced worker methods.
  - `FileDiscoveryService.discoverAndPersistUnfencedForTesting` explicitly isolates the test helper used by `JavaAstExtractionServiceIT`.
  - `PersistingJavaAstChunkConsumer.accept(context, batch)` throws `UnsupportedOperationException`, forcing `RepositoryIndexingOrchestrator` to pass `VersionFencingContext`.
- **Pre-resolution optimization (`WorkerReferenceResolutionService`):**
  - Calls `inventoryRepository.verifyOwnershipBeforeResolution(repositoryVersionId, fencing)` (`@Transactional(readOnly = true)`, non-locking `clock_timestamp()` check) before `loadVersionSymbols` and `DeterministicReferenceResolver.resolveAll`, while retaining full `FOR UPDATE` fencing inside `replaceVersionReferencesAndEdges`.

---

## 4. Integration & Unit Tests Added / Updated

- **New unit tests:**
  - `ConcurrentDeferralBackoffStrategyTest`: deterministic jittered exponential progression, `maxDelay` cap, `minDelay` floor under invalid random input, and `reset`.
  - `AnalyzePrHandlerTest`: verifies `READY` reuse and `CONCURRENT_INDEXING_IN_PROGRESS` deferral skip `acquireForPullRequestContext`, and verifies acquisition-before-clone ordering.
  - `FencingBoundaryValidationTest`: verifies null/blank `workerId` rejection in `FileDiscoveryService` and `WorkerFileInventoryRepository`, plus `UnsupportedOperationException` on unfenced `PersistingJavaAstChunkConsumer.accept`.
  - `WorkerReferenceResolutionServiceTest`: verifies stale workers fail fast before `loadVersionSymbols` or persistence.
  - Updated `WorkerJobExecutorTest` to verify deterministic `ConcurrentDeferralBackoffStrategy` integration.
- **Expanded PostgreSQL integration tests (`RepositoryVersionImmutabilityIT` — 7 tests total):**
  - Verifies zero `quill.workspace.acquire.attempts` during `ANALYZE_PR` `READY` reuse and concurrent deferral, plus `next_attempt_at` persisted strictly in the future.
  - `shouldRejectStaleSymbolReferenceAndEdgePersistenceAfterOwnershipTransfer`: verifies `clock_timestamp()` expiration rejection prior to reclaim and verifies Worker A's stale `attemptCount = 1` fencing is rejected across `upsertDiscoveredFiles`, `persistChunkSymbols`, `replaceVersionReferencesAndEdges`, `markVersionReady`, `markVersionPartial`, and `markVersionFailedForTerminalJob` after Worker B reclaims `attemptCount = 2`, leaving existing files, symbols, references, and edges intact.
  - `shouldSerializeProtectedTransactionAcrossTwoConnectionsDuringLeaseExpiryRace`: uses two independent JDBC `Connection`s (`SingleConnectionDataSource` manual transaction for Worker A, pooled connection for Worker B) to hold `FOR UPDATE` across real `clock_timestamp()` lease expiry inside `persistChunkSymbols`, proving Worker B's `claimNextJob` (`FOR UPDATE SKIP LOCKED`) returns `Optional.empty()` until Worker A commits, reclaims `attemptCount = 2` immediately afterward, and rejects subsequent Worker A writes with `attemptCount = 1`.
  - Covers `requestExplicitReindex` on `PARTIAL` snapshots and rejection while a live `RUNNING` job holds ownership.

---

## 5. Full Build & Test Verification

Executed clean full-reactor build:

```powershell
.\mvnw.cmd clean verify -T 1C
```

Observed results:
- **Reactor:** 7/7 modules `SUCCESS` (`BUILD SUCCESS`, `01:05 min` wall clock)
- **Checkstyle:** 0 violations across all 7 modules
- **Unit tests (Surefire):** 119 run, 0 failures, 0 errors, 0 skipped
  - `quill-code-indexer`: 49
  - `quill-dependency-graph`: 8
  - `quill-hybrid-retrieval`: 2
  - `quill-review-engine`: 2
  - `quill-backend`: 21
  - `quill-workers`: 37
- **Integration tests (Failsafe / PostgreSQL 17 Testcontainers + Redis):** 53 run, 0 failures, 0 errors, 0 skipped
  - `quill-backend`: 26
  - `quill-workers`: 27 (including all 7 tests in `RepositoryVersionImmutabilityIT`)

---

## 6. Remaining Limitations

- **Per-table `fencing_token` column:** No Flyway migrations were modified. Ownership fencing remains anchored to `analysis_jobs` (`id`, `worker_id`, `attempt_count`, `status`, `lease_expires_at`, `repository_version_id`). Any hypothetical future writer operating outside `analysis_jobs` would require a dedicated `repository_versions.fencing_token` migration.
- **Triggering `requestExplicitReindex`:** `requestExplicitReindex(versionId)` is hardened and integration-tested, while backend/UI scheduling for manual retries remains deferred to later phases.
- **Per-worker consecutive deferral tracking:** `ConcurrentDeferralBackoffStrategy` maintains deferral counts in process memory (without a schema migration for persistent `deferral_count`), so equal jitter (`[0.5 * base, base]`) prevents synchronized lockstep retries across multiple worker JVMs while single-worker retries apply full exponential backoff up to 30 seconds.
