# Phase 3B.0.2 — Post-Implementation Acceptance Audit

**Audit Target:** `docs/engineering/PHASE_3B_0_2_WORKER_FENCING_CORRECTIONS.md` and underlying implementation in `apps/workers`  
**Audit Date:** 2026-12-22  

---

## 1. Executive Verdict

**Verdict: PASS**

Every **HIGH** and **MEDIUM** gap from the Phase 3B.0.1 correctness audit (`PHASE_3B_0_1_CORRECTNESS_AUDIT.md`) has been resolved and independently verified in the codebase, SQL statements, transaction boundaries, lock order, and Testcontainers test suite:

- Ownership validation (`FOR UPDATE` on `repository_versions` followed by `FOR UPDATE` on `analysis_jobs` + post-lock `clock_timestamp()` lease revalidation) now executes inside the same `@Transactional` boundary as every protected write.
- Lock ordering across `repository_versions` and `analysis_jobs` is strictly acyclic (`repository_versions -> analysis_jobs`), and `WorkerJobRepository.claimNextJob` (`FOR UPDATE SKIP LOCKED`) cannot reclaim a job while a protected persistence transaction holds its row lock.
- Early `ANALYZE_PR` version acquisition/reuse in `AnalyzePrPlaceholderHandler` avoids Git cloning on `READY`/`PARTIAL` reuse and concurrent deferrals.
- Bounded jittered deferral backoff (`ConcurrentDeferralBackoffStrategy` + `WorkerJobRepository.deferConcurrentJob`) prevents tight polling and synchronized retries without consuming retry attempts.
- Null/blank `workerId` values fail closed across all worker execution paths.
- Real PostgreSQL multi-connection integration tests in `RepositoryVersionImmutabilityIT` prove stale file, symbol, reference, dependency-edge, and version-state rejections as well as lock-serialized reclaim behavior across lease expiry.

Only minor **LOW** engineering/hygiene observations remain; none block Phase 3B.1.

---

## 2. Severity-Classified Findings

### CRITICAL
None.

### HIGH
None.

### MEDIUM
None.

### LOW

#### L1 — Legacy Unfenced Public Overloads Retained for Test Compatibility
- **Location:** `WorkerFileInventoryRepository` (`upsertDiscoveredFiles(UUID, List)`, `markVersionIndexing(UUID)`, `markVersionReady(UUID)`, `markVersionPartial(UUID)`, `markVersionFailed(UUID)`), `WorkerSymbolPersistenceRepository` (`persistChunkSymbols(UUID, Map, Set)`), and `WorkerReferencePersistenceRepository` (`replaceVersionReferencesAndEdges(UUID, List, String)`).
- **Observation:** Inspection confirms zero production callers in `src/main/java` invoke these unfenced overloads (used only by legacy persistence ITs `WorkerExecutionIT`, `WorkerSymbolPersistenceIT`, and `WorkerReferencePersistenceIT`). `FileDiscoveryService.discoverAndPersist`, `PersistingJavaAstChunkConsumer.accept(ctx, batch)`, and `WorkerReferenceResolutionService.resolveAndPersist` fail closed. However, leaving those non-test-named overloads `public` on `@Repository` beans means future contributors must rely on review/Javadoc conventions rather than compiler/method naming alone.

#### L2 — `ANALYZE_PR` Does Not Pre-Validate Hex Format of `headSha` Before DB Acquisition
- **Location:** `RepositoryIngestionService.requireValidPullRequestContext` & `AnalyzePrPlaceholderHandler.executeWithDiscoveryResult`.
- **Observation:** `IndexRepositoryHandler` validates `targetSha` against `SHA1_HEX_PATTERN` before touching `repository_versions`. For `ANALYZE_PR`, `ctx.headSha()` is passed directly to `acquireOrReuseVersionForIndexing` before Git checkout. If a malformed non-hex `head_sha` existed in `pull_request_revisions` (which allows arbitrary `VARCHAR(40)`), a `repository_versions` row would be created in `INDEXING` and transitioned to `FAILED` once checkout fails, rather than failing before version creation. Additionally, `shouldNeverDowngradeReadyVersionWhenNewJobFails` in `RepositoryVersionImmutabilityIT` now exercises failing a newly created `missingSha` version row (leaving the separate `READY` version untouched) rather than testing `markVersionFailedForTerminalJob` directly against `readyVersionId`; direct `READY` protection in `markVersionFailedForTerminalJob` is instead verified in `shouldRejectStaleWorkerMutationsAfterLeaseLossOrFreshCompletion`.

#### L3 — Process-Local Deferral History & Retained Prior Partial Artifacts Pending Reindex
- **Location:** `ConcurrentDeferralBackoffStrategy` and `WorkerFileInventoryRepository.requestExplicitReindex`.
- **Observation:**
  1. Because no Flyway schema change was added for persistent `deferral_count`, `ConcurrentDeferralBackoffStrategy` tracks consecutive deferrals per job in an in-memory bounded `ConcurrentHashMap` (`MAX_TRACKED_JOBS = 10_000`). Multiple separate worker JVMs sharing no memory will each apply first-attempt jitter (`1000ms..2000ms`) rather than escalating across processes, though lockstep polling is still prevented by jitter and the 1s floor.
  2. `requestExplicitReindex(versionId)` resets `repository_versions` (`index_status = 'PENDING', indexed_at = NULL`) without deleting prior `PARTIAL`/`FAILED` child rows; those rows are cleaned up incrementally during `upsertDiscoveredFiles` / `persistChunkSymbols` / `replaceVersionReferencesAndEdges`, while `index_status` stays non-`READY` (`PENDING`/`INDEXING`/`PARTIAL`/`FAILED`) throughout. No production endpoint or scheduler currently calls `requestExplicitReindex`.

---

## 3. Code & SQL Verification Inventory

### Atomic Ownership Fencing (`WorkerFileInventoryRepository`, `WorkerSymbolPersistenceRepository`, `WorkerReferencePersistenceRepository`)

1. **Same-transaction enforcement:**
   - `WorkerFileInventoryRepository`: `acquireOrReuseVersionForIndexing`, `acquireExistingVersionForIndexing`, `upsertDiscoveredFiles(..., VersionFencingContext)`, `markVersionReady(..., VersionFencingContext)`, `markVersionPartial(..., VersionFencingContext)`, and `markVersionFailedForTerminalJob` are all `@Transactional`.
   - `WorkerSymbolPersistenceRepository.persistChunkSymbols(..., VersionFencingContext)` (`@Transactional`) calls `inventoryRepository.assertFencedOwnership` inside the same active Spring transaction (`PROPAGATION_REQUIRED`).
   - `WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges(..., VersionFencingContext)` (`@Transactional`) calls `inventoryRepository.assertFencedOwnership` inside the same active Spring transaction.
2. **Row locking & post-lock `clock_timestamp()` revalidation (`assertFencedOwnership` / `assertActiveJobLease`):**
   - Step 1 (`lockVersionById`): `SELECT id, index_status, indexed_at FROM repository_versions WHERE id = ? FOR UPDATE` — immediately throws `JobOwnershipLostException` if missing or `'READY'`.
   - Step 2 (`lockJobById` inside `assertActiveJobLease`): `SELECT status, worker_id, attempt_count FROM analysis_jobs WHERE id = ? FOR UPDATE` — validates `status = 'RUNNING'`, `Objects.equals(fencing.workerId(), jobRow.workerId())`, and `jobRow.attemptCount() == fencing.attemptCount()`.
   - Step 3 (post-lock expiry revalidation): `SELECT (lease_expires_at IS NULL OR lease_expires_at >= clock_timestamp()) FROM analysis_jobs WHERE id = ? AND worker_id = ? AND status = 'RUNNING' AND attempt_count = ?` — evaluated after holding the row lock against real PostgreSQL wall-clock `clock_timestamp()`.
   - Step 4 (`findOtherLiveRunningOwner`): checks `aj.lease_expires_at IS NULL OR aj.lease_expires_at >= clock_timestamp()`.
3. **Closed-by-default worker boundaries:**
   - `requireValidFencing` throws `JobOwnershipLostException` for `null` fencing, `null` `jobId`, `null`/blank `workerId`, or `attemptCount < 1`.
   - `FileDiscoveryService.discoverAndPersist(ClaimedWorkerJob, PrWorkspaceLease)` rejects `null`/blank `workerId`; test-only unfenced path is isolated as `discoverAndPersistUnfencedForTesting`.
   - `PersistingJavaAstChunkConsumer.accept(JavaAstExtractionContext, BatchJavaParseResult)` throws `UnsupportedOperationException`.
   - `WorkerReferenceResolutionService` exposes only `resolveAndPersist(..., VersionFencingContext)` (`fencing` non-null) and calls `inventoryRepository.verifyOwnershipBeforeResolution` (`@Transactional(readOnly = true)`, non-locking `clock_timestamp()` pre-check) prior to `loadVersionSymbols` and `DeterministicReferenceResolver.resolveAll`.
4. **Lease-expiry race analysis (Worker A vs. Worker B):**
   - If Worker A acquires `FOR UPDATE` on `repository_versions` and `analysis_jobs(jobA)` while its lease is valid and its lease expires while that protected transaction remains open, Worker B calling `claimNextJob` (`FOR UPDATE SKIP LOCKED`) skips `jobA` and returns `Optional.empty()` — preventing simultaneous ownership.
   - Only after Worker A commits or rolls back its legitimate transaction can Worker B reclaim `jobA` (`attempt_count + 1`, `worker_id = workerB`).
   - Any subsequent call by Worker A (`attempt_count = 1`, `worker_id = workerA`) either sees expired `clock_timestamp()` (if before reclaim) or fails `worker_id` / `attempt_count` validation after locking `analysis_jobs` (if after reclaim), throwing `JobOwnershipLostException` before mutating any row.

---

## 4. Transaction-Boundary and Lock-Order Analysis

| Method / Class | Tables Locked & Order | Wait / Deadlock Risk |
|---|---|---|
| `WorkerJobRepository.claimNextJob` | `analysis_jobs` only (`FOR UPDATE SKIP LOCKED` + `UPDATE`) | Never touches `repository_versions`; skips locked rows immediately. |
| `WorkerJobRepository.deferConcurrentJob` / `renewLease` / `markCompleted` / `recordFailure` / `recordPermanentFailure` | `analysis_jobs` only (`UPDATE ... WHERE id = ?`) | Never touches `repository_versions` (and never modifies `repository_version_id`, avoiding FK locks on `repository_versions`). |
| `WorkerFileInventoryRepository.acquireOrReuseVersionForIndexing` | 1. `repository_versions` (`INSERT ON CONFLICT DO NOTHING`, then `FOR UPDATE` via `lockVersionByRepoAndSha`)<br>2. `analysis_jobs` (`FOR UPDATE` via `assertActiveJobLease`, then `UPDATE` to link version) | Strictly ordered `repository_versions -> analysis_jobs`. |
| `WorkerFileInventoryRepository.acquireExistingVersionForIndexing` | 1. `repository_versions` (`FOR UPDATE` via `lockVersionById`)<br>2. `analysis_jobs` (`FOR UPDATE` via `assertActiveJobLease`, then `UPDATE`) | Strictly ordered `repository_versions -> analysis_jobs`. |
| `WorkerFileInventoryRepository.assertFencedOwnership` (used by file, symbol, ref/edge, `READY`, `PARTIAL` mutations) | 1. `repository_versions` (`FOR UPDATE` via `lockVersionById`)<br>2. `analysis_jobs` (`FOR UPDATE` via `assertActiveJobLease`)<br>3. Child writes (`files`/`symbols`/`symbol_references`/`dependency_edges` acquire `FOR KEY SHARE` on already `FOR UPDATE`-locked `repository_versions`) | Strictly ordered `repository_versions -> analysis_jobs`. |
| `WorkerFileInventoryRepository.markVersionFailedForTerminalJob` | 1. `repository_versions` (`FOR UPDATE` via `lockVersionById`)<br>2. `analysis_jobs` (`FOR UPDATE` via `lockJobById`)<br>3. `UPDATE repository_versions` | Strictly ordered `repository_versions -> analysis_jobs`. |
| `WorkerFileInventoryRepository.requestExplicitReindex` | `repository_versions` (`FOR UPDATE` via `lockVersionById`), plain read on `analysis_jobs` | No lock inversion or cycle possible. |

**Deadlock conclusion:** No execution path acquires `analysis_jobs` and then waits on `repository_versions`. All dual-table lock paths acquire `repository_versions` before `analysis_jobs`. No deadlock cycle or lock inversion exists. Long-running Git operations, filesystem scans, AST parsing, and in-memory reference resolution all execute **outside** database transactions.

---

## 5. Early Acquisition, Deferral Backoff, & Architecture Review

- **Early `ANALYZE_PR` acquisition (`AnalyzePrPlaceholderHandler` + `RepositoryIngestionService` + `RepositoryIndexingOrchestrator`):**
  - Verified `AnalyzePrPlaceholderHandler` resolves `PrIngestionContext` (`requireValidPullRequestContext`) and acquires/reuses `repository_versions` before calling `acquireForPullRequestContext(ctx)`.
  - Verified `READY`/`PARTIAL` reuse returns immediately without cloning; `CONCURRENT_INDEXING_IN_PROGRESS` throws `ConcurrentVersionIndexingException` before cloning; `try (var lease = ...)` guarantees workspace lock release on normal return, exception, or cancellation.
  - Verified re-invocation of `fileDiscoveryService.discoverAndPersist` inside `RepositoryIndexingOrchestrator.indexWorkspace` excludes `selfJobId` in `findOtherLiveRunningOwner`, so the owning worker proceeds without self-conflict, while also catching lease loss occurring during Git cloning.
  - Verified retryable acquisition failures preserve `INDEXING` (consistent with `WorkerExecutionIT.shouldExhaustRetriesForRetryableJobFailure`), while non-`RUNNING` jobs do not block retries or other workers in `findOtherLiveRunningOwner`, and terminal failures transition `'INDEXING' -> 'FAILED'` via `markVersionFailedForTerminalJob`.
- **Deferral backoff (`ConcurrentDeferralBackoffStrategy` & `WorkerJobRepository.deferConcurrentJob`):**
  - Verified `nextDelay` computes `min(maxDelayMs, max(minDelayMs, baseDelayMs * 2^min(k-1, 10))) * (0.5 + 0.5 * clamp(sample, 0, 1))`, bounded within `[1000ms, 30000ms]` defaults, with `NaN`/out-of-range sample clamping and `MAX_TRACKED_JOBS = 10_000` bound.
  - Verified `deferConcurrentJob` decrements `attempt_count = GREATEST(0, attempt_count - 1)`, clears `worker_id` and `lease_expires_at`, sets `status = 'PENDING'`, and sets `next_attempt_at = clock_timestamp() + (? * interval '1 millisecond')` with a `>= 100ms` floor in SQL.
  - Verified `WorkerJobExecutor` calls `deferralBackoffStrategy.reset(job.id())` on completion, cancellation/ownership loss, permanent failure, retryable failure, and failed deferral.
- **Regression & config review:**
  - `apps/workers/src/main/resources/application.yml` retains production `${QUILL_JOBS_QUEUE_KEY:quill:jobs:notify}` untouched.
  - `apps/workers/src/test/resources/application-test.yml` uses `quill:jobs:notify:test-workers`, and `IndexRepositoryWorkerIT` and `PrivateGitHttpAuthenticationIT` inject `@Value("${quill.jobs.redis-queue-key}")` instead of deleting `apps/backend`'s `"quill:jobs:notify:test"` key during parallel `-T 1C` runs.
  - No Flyway migrations (V1–V7), GitHub App credential flows, SHA verification rules, workspace symlink protections, or Phase 3A explorer backend/frontend code were altered or regressed.

---

## 6. Test Coverage Matrix

### Integration Tests (`RepositoryVersionImmutabilityIT` — 7/7 Passed against PostgreSQL 17 Testcontainers)

| Test Method | Behavior Covered | Concurrency Mechanism | Key Assertions & Regressions Caught |
|---|---|---|---|
| `shouldKeepReadyVersionImmutableAndReuseAcrossIndexAndAnalyzeJobs` | `READY` immutability, zero-clone `ANALYZE_PR` reuse, `INDEX_REPOSITORY` reuse, distinct SHAs isolated | Sequential `WorkerJobExecutor` | Exact `indexed_at`, `files.id`, `symbols.id`, `symbol_references` count, `dependency_edges` count, `quill.workspace.acquire.attempts` unchanged on reuse, distinct `v2 != v1`. |
| `shouldCoordinateConcurrentAcquisitionsAndDeferCompetingJobWithoutConsumingAttempts` | Concurrent version acquisition race; deferral for both `INDEX_REPOSITORY` and `ANALYZE_PR` | `ExecutorService(2)` + `CountDownLatch` start gate for acquisition; sequential `WorkerJobExecutor` for deferrals | Exactly `[ACQUIRED_FOR_INDEXING, CONCURRENT_INDEXING_IN_PROGRESS]`; deferred jobs revert to `PENDING` with `attempt_count = 0`, `next_attempt_at > databaseClockTimestamp()`, and `0` workspace acquire attempts for `ANALYZE_PR`. |
| `shouldRejectStaleWorkerMutationsAfterLeaseLossOrFreshCompletion` | Rejection of stale `files`, `PARTIAL`, `READY`, and terminal `FAILED` mutations after ownership loss/completion | Sequential DB setup + `WorkerJobExecutor` | `JobOwnershipLostException` and `markVersionFailedForTerminalJob == false`; `READY` and `indexed_at` preserved. |
| `shouldNeverDowngradeReadyVersionWhenNewJobFails` | Failed `ANALYZE_PR` job (`missingSha`) cannot downgrade an existing `READY` version | Sequential `WorkerJobExecutor` | Failing job reaches `FAILED`; `readyVersionId` stays `READY` with unchanged `indexed_at` *(see L2 regarding version re-linking)*. |
| `shouldProtectPartialAndFailedVersionsUntilExplicitReindex` | `PARTIAL` reuse, `FAILED` fast-fail, controlled `requestExplicitReindex` for `FAILED` and `PARTIAL`, active-owner & `READY` rejection | Sequential `WorkerJobExecutor` + `requestExplicitReindex` | `PARTIAL` preserved on normal reuse; active `RUNNING` owner blocks `requestExplicitReindex`; `FAILED -> PENDING -> READY` and `PARTIAL -> PENDING -> READY` succeed; `READY` rejects `requestExplicitReindex`. |
| `shouldRejectStaleSymbolReferenceAndEdgePersistenceAfterOwnershipTransfer` | `clock_timestamp()` expiration prior to reclaim; new-attempt fencing (`attempt 1` rejected after `attempt 2` reclaim) across files, symbols, references, edges, and `READY`/`PARTIAL`/`FAILED` transitions | Sequential `WorkerJobRepository.claimNextJob` reclaim + direct repository calls | Pre-reclaim `upsertDiscoveredFiles` fails with `"expired"`; after reclaim (`attemptCount == 2`), `upsertDiscoveredFiles`, `persistChunkSymbols`, `replaceVersionReferencesAndEdges`, `markVersionReady`, `markVersionPartial`, and `markVersionFailedForTerminalJob` all fail/reject while seeded file, symbols, `existing-ref-1`, and `DEPENDS_ON` edge remain intact. |
| `shouldPreventSimultaneousReclaimWhileProtectedTransactionHoldsRowLockAcrossLeaseExpiry` | Actual mid-transaction lease-expiry race across two independent JDBC connections | Two independent `Connection`s (`SingleConnectionDataSource` uncommitted TX on `connA`, pooled `connB`) + `CountDownLatch` + real PostgreSQL `clock_timestamp()` expiry wait | While `connA` holds `FOR UPDATE` inside `persistChunkSymbols` after `lease_expires_at < clock_timestamp()`, `connB` `claimNextJob` returns `Optional.empty()`; after `connA.commit()`, `connB` reclaims `attemptCount == 2`; subsequent `attemptCount == 1` writes (`persistChunkSymbols`, `markVersionReady`) fail with `JobOwnershipLostException` and commit no stale rows. |

### Unit Tests (Newly Added / Updated in Phase 3B.0.2)

- `ConcurrentDeferralBackoffStrategyTest` (2 tests): deterministic `DoubleSupplier` jittered exponential progression, `maxDelay` cap, `minDelay` floor on `Double.NaN`, and `reset`.
- `AnalyzePrHandlerTest` (3 tests): verifies `REUSED_READY` and `CONCURRENT_INDEXING_IN_PROGRESS` never call `acquireForPullRequestContext`, and verifies `requireValidPullRequestContext -> acquireOrReuseVersionForIndexing -> acquireForPullRequestContext -> indexWorkspace -> lease.close()` ordering.
- `FencingBoundaryValidationTest` (3 tests): verifies `JobOwnershipLostException` for null/blank `workerId` in `FileDiscoveryService` and `WorkerFileInventoryRepository`, and `UnsupportedOperationException` for unfenced `PersistingJavaAstChunkConsumer.accept`.
- `WorkerReferenceResolutionServiceTest` (1 test): verifies stale worker rejection (`verifyOwnershipBeforeResolution`) prevents `loadVersionSymbols` and `replaceVersionReferencesAndEdges`.
- `WorkerJobExecutorTest` (updated deferral test among 7 tests): verifies deterministic jittered delay delegation to `deferConcurrentJob`.

### Observed Full-Reactor Verification (`.\mvnw.cmd clean verify -T 1C`)

- **Reactor:** 7/7 modules `SUCCESS` (`BUILD SUCCESS`, 01:05 min)
- **Checkstyle:** 0 violations across all 7 modules
- **Unit tests (Surefire):** 119 passed, 0 failures, 0 errors, 0 skipped (`quill-code-indexer`: 49, `quill-dependency-graph`: 8, `quill-hybrid-retrieval`: 2, `quill-review-engine`: 2, `quill-backend`: 21, `quill-workers`: 37)
- **Integration tests (Failsafe):** 53 passed, 0 failures, 0 errors, 0 skipped (`quill-backend`: 26, `quill-workers`: 27)

---

## 7. Remaining Risks, Required Corrections & Phase 3B.1 Recommendation

- **Required Corrections Before Phase 3B.1:** None.
- **Optional Non-Blocking Follow-ups:**
  1. Rename or package-restrict the remaining legacy 1/2/3-arg unfenced repository helper overloads (`L1`) to `*UnfencedForTesting` when legacy persistence ITs are next updated.
  2. Add hex-format validation on `ctx.headSha()` in `requireValidPullRequestContext` (`L2`) and wire `requestExplicitReindex` when backend/UI manual retry triggers are built (`L3`).
- **Phase 3B.1 Recommendation:** **GO — Phase 3B.1 (PR Diff Ingestion & Symbol Impact Analysis) may begin.** Version immutability, row-locked concurrency coordination, stale-worker fencing, and deferral backoff provide a sound persistence foundation for diff ingestion.
