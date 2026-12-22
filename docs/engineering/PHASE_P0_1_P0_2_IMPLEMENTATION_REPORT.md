# Quill Engineering Report — Phase P0.1 & P0.2 Implementation

**Project:** Quill (`C:\Users\rehan\Quill`)  
**Scope:** P0.1 Pull Request Read API Repair, P0.2 `INDEX_REPOSITORY` Worker Pipeline Execution & Reliability Hardening, Private Repository Credential Audit, and Verification  
**Stack:** Java 21, Spring Boot 4.0.10, Maven Multi-Module, PostgreSQL 17 + pgvector, Flyway V1–V7, Redis 7, JGit, Tree-sitter Java

---

## 1. Executive Summary

Phase P0.1 and P0.2 resolved two foundational runtime blockers between Quill's API, database schema, and asynchronous worker pipeline:

1. **P0.1 — Pull Request Detail SQL Repair:** Fixed a broken SQL query in `PullRequestReadJdbcRepository.loadFindings(UUID)` that queried non-existent columns (`rf.file_id` and `rf.explanation`) against Flyway V5 `review_findings` (`file_path` and `body`), preserving `ReviewFindingInfo` DTO compatibility (`body` mapped into `explanation`) and verifying behavior against PostgreSQL 17 in `PullRequestReadJdbcRepositoryIT`.
2. **P0.2 — Full `INDEX_REPOSITORY` Pipeline & Worker Hardening:** Implemented extensible `WorkerJobHandler` map dispatch in `WorkerJobExecutor`, extracted a shared non-transactional `RepositoryIndexingOrchestrator`, implemented `IndexRepositoryHandler` reusing Phase 2A–2E.3 workspace/discovery/AST/reference infrastructure, implemented explicit `repository_versions.index_status` lifecycle transitions (`PENDING -> INDEXING -> READY / PARTIAL / FAILED`), hardened worker heartbeats and cooperative cancellation on lease loss, and audited the credential gap preventing private GitHub repository cloning.

No database migrations, frontend code, LLM/vector retrieval stages, or auth/RBAC rules were modified.

---

## 2. Root Cause & Fix — P0.1 Pull Request Detail SQL Failure

### Root Cause
In `apps/backend/src/main/java/dev/quill/backend/persistence/jdbc/PullRequestReadJdbcRepository.java`, `loadFindings(UUID revisionId)` previously executed:

```sql
SELECT rf.id, rf.severity, rf.source, rf.category, f.file_path,
       rf.start_line, rf.end_line, rf.title, rf.explanation,
       rf.suggested_fix, rf.confidence
FROM review_findings rf
JOIN files f ON f.id = rf.file_id
WHERE rf.pull_request_revision_id = ?
ORDER BY rf.created_at ASC, rf.id ASC
```

Flyway `V5__review_findings_and_evidence.sql` defines `review_findings` with `file_path TEXT NOT NULL` and `body TEXT NOT NULL` directly on `review_findings`, and has neither a `file_id` column nor an `explanation` column. As a result, `getPullRequestDetail(UUID)` failed at runtime with PostgreSQL SQL errors whenever a pull request had a `latest_revision_id`.

### Implemented Fix & DTO Compatibility
Updated `PullRequestReadJdbcRepository.loadFindings(UUID)` to select `rf.file_path` and `rf.body` directly from `review_findings rf` without joining `files`, mapping `rs.getString("body")` into the existing `PullRequestDetailDto.ReviewFindingInfo.explanation()` record component to preserve REST API and frontend JSON contract stability.

### P0.1 Regression Coverage
Added `apps/backend/src/test/java/dev/quill/backend/persistence/PullRequestReadJdbcRepositoryIT.java` (4 integration tests against real PostgreSQL 17):
- PR with revision and 0 findings.
- Single finding mapping `rf.body -> explanation` and `rf.file_path -> filePath` even when `files` has zero rows.
- Chronological ordering (`created_at ASC, id ASC`), nullable `suggested_fix`, and strict `latest_revision_id` isolation (older revision findings do not leak into detail views or summary `findingsCount`).
- `ResourceNotFoundException` on unknown PR ID.

---

## 3. Worker Job Dispatch & Shared Indexing Architecture (P0.2)

### Extensible Handler Dispatch
Replaced the hardcoded `if ("ANALYZE_PR" ...)` branch in `WorkerJobExecutor` with a `WorkerJobHandler` strategy interface (`supportedJobType()`, `execute(ClaimedWorkerJob, BatchCancellationToken)`):

- `IndexRepositoryHandler` handles `INDEX_REPOSITORY`.
- `AnalyzePrPlaceholderHandler` handles `ANALYZE_PR` while preserving its existing `execute(ClaimedWorkerJob)` method signature.
- `WorkerJobExecutor` builds an immutable `Map<String, WorkerJobHandler>` from Spring-injected `List<WorkerJobHandler>`, failing fast on duplicate job types at startup and throwing `PermanentJobFailureException` on unknown `jobType`.

### Payload & Context Validation for `INDEX_REPOSITORY`
Added `WorkerJobRepository.RepositoryIndexContext`, `loadRepositoryIndexContext(UUID jobId)`, and `findJobRepositoryVersionId(UUID jobId)`.

In `RepositoryIngestionService`, shared workspace acquisition logic into private `acquireAndVerify(...)` reused by both `acquireForPullRequestJob(ClaimedWorkerJob)` and `acquireForRepositoryIndexJob(ClaimedWorkerJob, RepositoryIndexContext)`:
- `requireValidRepositoryIndexContext(ClaimedWorkerJob)` validates before cloning:
  1. `target_sha` is non-null and matches 40-char hex SHA-1 (`^[0-9a-fA-F]{40}$`).
  2. Linked `repositories` row and `repository_version_id` exist (`repository_version_id IS NOT NULL`).
  3. `repository_versions.commit_sha` equals `analysis_jobs.target_sha`.
- Failures on these validations throw `PermanentJobFailureException` (`status = 'FAILED'`, zero retries).
- Valid jobs check out the exact requested `targetSha` (not remote branch `HEAD`), throwing non-retryable `RepositoryIngestionException(FailureKind.REVISION_NOT_FOUND)` if the commit does not exist in the repository.

### Shared Indexing Pipeline
Extracted `RepositoryIndexingOrchestrator` (`@Service`) encapsulating the non-transactional pipeline under an active `PrWorkspaceLease`:
1. Cooperative cancellation check (`BatchCancellationToken`) before and after `FileDiscoveryService.discoverAndPersist(jobId, lease)`.
2. Single-pass `JavaAstExtractionService.extractWithReferences(..., cancellationToken)` streaming AST chunks to `PersistingJavaAstChunkConsumer` (skipping symbol writes if cancelled) and collecting `ExtractedFileReferences`.
3. Detection of systemic chunk persistence failure (`batchesProcessed > 0 && consumerFailures >= batchesProcessed` throws `IllegalStateException` instead of silently succeeding).
4. Cooperative cancellation check prior to `WorkerReferenceResolutionService.resolveAndPersist(...)`, and again prior to finalizing `repository_versions`.
5. Explicit `repository_versions` lifecycle transition (`READY` vs `PARTIAL`).

---

## 4. `repository_versions.index_status` Lifecycle & Transaction Boundaries

Extended `WorkerFileInventoryRepository`:
- **`resolveOrCreateRepositoryVersion(UUID, String)`:** Changed `ON CONFLICT (repository_id, commit_sha) DO NOTHING` to `ON CONFLICT (repository_id, commit_sha) DO UPDATE SET index_status = 'INDEXING', indexed_at = NULL RETURNING id` so backend pre-created `PENDING` rows (or re-indexed `FAILED`/`PARTIAL`/`READY` versions) properly transition into `INDEXING`.
- **`markVersionIndexing(UUID)`:** Sets `index_status = 'INDEXING', indexed_at = NULL` immediately when `IndexRepositoryHandler` begins a validated job.
- **`markVersionReady(UUID)`:** Sets `index_status = 'READY', indexed_at = now()` only when indexing completes without cancellation, AST `FAILED`/`RESOURCE_LIMITED`/`CANCELLED` outcomes, consumer batch failures, or `SKIPPED_UNREADABLE` files (empty-Java/docs-only repos cleanly transition to `READY`).
- **`markVersionPartial(UUID)`:** Sets `index_status = 'PARTIAL', indexed_at = NULL` when discovery hits `SKIPPED_UNREADABLE` files or AST extraction hits non-total `failedCount`, `resourceLimitedCount`, `cancelledCount`, or partial `consumerFailures`.
- **`markVersionFailed(UUID)`:** Sets `index_status = 'FAILED', indexed_at = NULL WHERE id = ? AND index_status <> 'READY'`. Preserving `READY` guards against clobbering an already-healthy snapshot on pre-discovery failures (whereas active re-indexing has already transitioned the row to `INDEXING`).

Long-running Git clone/fetch, filesystem walking, and Tree-sitter parsing stay outside database transactions while holding `PrWorkspaceLease`. Short transactions remain scoped to individual JDBC repository methods.

---

## 5. Worker Heartbeat, Lease-Loss & Retry Hardening

Updated `WorkerJobExecutor`:
1. **Resilient Heartbeat Execution:** Wrapped `jobRepository.renewLease(...)` in `try/catch (RuntimeException ex)` so a single transient PostgreSQL error logs a warning, increments `quill.job.heartbeat_errors`, and keeps the `ScheduledExecutorService` alive instead of silently cancelling future heartbeats.
2. **Ownership-Loss Detection & Cooperative Cancellation:** When `renewLease(...)` returns `false`, `WorkerJobExecutor` sets `ownershipLost = true`, increments `quill.job.lease_lost`, and calls `cancellationToken.cancel()`.
3. **No Stale Writes After Lease Loss:** Added `JavaAstExtractionService.extractWithReferences(..., BatchCancellationToken)` and cancellation guards in `RepositoryIndexingOrchestrator`. On `JobOwnershipLostException` with `ownershipLost == true`, `WorkerJobExecutor` aborts without calling `markCompleted`, `recordFailure`, `recordPermanentFailure`, or `markVersionFailed`.
4. **Accurate Terminal Failure Transitions:** `markLinkedRepositoryVersionFailed(jobId)` runs only if `ownershipLost` is false AND `recordPermanentFailure(...)` returned `true` or retryable `recordFailure(...)` returned `true` (indicating `attempt_count >= max_attempts`). Non-terminal retries leave `repository_versions` in `INDEXING`/`PENDING`.

---

## 6. Private Repository Support Investigation (Audit Only)

### Current Blocker
`apps/workers` cannot clone private GitHub repositories because:
1. `WorkspaceConfiguration.gitCredentialProvider()` wires `new UnauthenticatedGitCredentialProvider()`, whose `resolveCredentials(UUID repositoryId, URI remoteUri)` always returns `Optional.empty()`.
2. `apps/backend` already implements RS256 App JWT signing and short-lived token minting in `GitHubAppClient.createInstallationAccessToken(long installationId)` (`POST https://api.github.com/app/installations/{id}/access_tokens`), but that method is `private` inside `apps/backend` and `apps/workers` has no compile dependency on `apps/backend` or `quill.github.*` config properties.
3. Database linkage already exists in V1: `repositories.installation_id -> github_installations.id`, where `github_installations.github_installation_id` (and `status = 'ACTIVE'`) supplies the exact GitHub App installation ID needed to mint an installation token for `repositories.id`.

### Recommended Minimal Design for Next Milestone
1. Extract a small GitHub App JWT/installation-token client (`createInstallationAccessToken(long installationId)`) into a shared Maven library module or lightweight client usable by both `apps/backend` and `apps/workers`, reading existing `.env` properties (`GITHUB_APP_ID`, `GITHUB_APP_PRIVATE_KEY_PATH`).
2. Add a query on `WorkerJobRepository` resolving `github_installations.github_installation_id` for `repositories.id` where `gi.status = 'ACTIVE'` and `r.is_private = true` (or any active GitHub installation).
3. Implement `GitHubAppCredentialProvider implements GitCredentialProvider` in `apps/workers`, returning `new GitCredentials("x-access-token", token)` (already masked in `toString()`) strictly for validated `https://github.com/...` URIs, with short in-memory caching below GitHub's 1-hour expiry and explicit failure telemetry when installation credentials cannot be minted.

---

## 7. Files Created and Modified

### Modified Files
- `apps/backend/src/main/java/dev/quill/backend/persistence/jdbc/PullRequestReadJdbcRepository.java`
- `apps/workers/src/main/java/dev/quill/workers/persistence/WorkerFileInventoryRepository.java`
- `apps/workers/src/main/java/dev/quill/workers/persistence/WorkerJobRepository.java`
- `apps/workers/src/main/java/dev/quill/workers/ast/JavaAstExtractionService.java`
- `apps/workers/src/main/java/dev/quill/workers/ingestion/RepositoryIngestionService.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/AnalyzePrPlaceholderHandler.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/WorkerJobExecutor.java`
- `apps/workers/src/test/java/dev/quill/workers/AbstractWorkersPostgresIntegrationTest.java` *(added `V7__symbol_references_and_resolution_evidence.sql` to align worker Testcontainers schema with Flyway V1–V7)*
- `apps/workers/src/test/java/dev/quill/workers/execution/WorkerExecutionIT.java` *(updated `shouldExhaustRetriesForRetryableJobFailure` to simulate `TRANSIENT_NETWORK_ERROR` retry exhaustion while verifying `PENDING -> INDEXING -> FAILED` transition instead of relying on removed `UnsupportedOperationException`)*

### Created Files
- `apps/backend/src/test/java/dev/quill/backend/persistence/PullRequestReadJdbcRepositoryIT.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/WorkerJobHandler.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/PermanentJobFailureException.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/JobOwnershipLostException.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/RepositoryIndexingOrchestrator.java`
- `apps/workers/src/main/java/dev/quill/workers/execution/IndexRepositoryHandler.java`
- `apps/workers/src/test/java/dev/quill/workers/execution/WorkerJobExecutorTest.java`
- `apps/workers/src/test/java/dev/quill/workers/execution/IndexRepositoryHandlerTest.java`
- `apps/workers/src/test/java/dev/quill/workers/execution/RepositoryIndexingOrchestratorTest.java`
- `apps/workers/src/test/java/dev/quill/workers/execution/IndexRepositoryWorkerIT.java`
- `docs/engineering/PHASE_P0_1_P0_2_IMPLEMENTATION_REPORT.md`

---

## 8. Verification Results

### 1. Backend & Engine Unit Tests
Command: `.\mvnw.cmd -pl apps/backend -am test`  
Result: **PASSED** (`BUILD SUCCESS`, `15/15` unit tests in `quill-backend`, plus all unit tests in `quill-code-indexer`, `quill-dependency-graph`, `quill-hybrid-retrieval`, and `quill-review-engine`).

### 2. Workers & Engine Unit Tests + Checkstyle
Command: `.\mvnw.cmd -pl apps/workers -am checkstyle:check test`  
Result: **PASSED** (`BUILD SUCCESS`, `0` Checkstyle violations, `17/17` unit tests in `quill-workers` including `WorkerJobExecutorTest`, `IndexRepositoryHandlerTest`, `RepositoryIndexingOrchestratorTest`, and `ReferenceKeyAndEdgeMappingTest`, plus all engine module unit tests).

### 3. P0.1 Backend Integration Tests
Command: `.\mvnw.cmd -pl apps/backend failsafe:integration-test failsafe:verify "-Dit.test=PullRequestReadJdbcRepositoryIT"`  
Result: **PASSED** (`Tests run: 4, Failures: 0, Errors: 0, Skipped: 0`, Flyway applied `v1`–`v7` on PostgreSQL 17.12).

### 4. P0.2 & Regression Workers Integration Tests
Command: `.\mvnw.cmd -pl apps/workers failsafe:integration-test failsafe:verify "-Dit.test=IndexRepositoryWorkerIT,WorkerExecutionIT,WorkerSymbolPersistenceIT,JavaAstExtractionServiceIT"`  
Result: **PASSED** (`Tests run: 13, Failures: 0, Errors: 0, Skipped: 0`, verified against PostgreSQL 17, Redis, and local JGit repositories).

### 5. Full Multi-Module Build (`clean verify -T 1C`)
Command: `.\mvnw.cmd clean verify -T 1C`  
Result:
- `Checkstyle`: **0 violations** across all 7 modules.
- `quill-parent`, `quill-code-indexer`, `quill-dependency-graph`, `quill-hybrid-retrieval`, `quill-review-engine`: **PASSED**.
- **Pre-existing out-of-scope integration test failures observed (`3` tests):**
  1. `apps/backend/.../RepositoryReadJdbcRepositoryIT.java:43` (`aggregatesLatestVersionOnlySupportsSearchPagingAndHandlesNullVersion`): expected `IllegalArgumentException`, actual `org.springframework.dao.InvalidDataAccessApiUsageException` (Spring `@Repository` exception translation wraps `IllegalArgumentException`).
  2. `apps/backend/.../SchemaMigrationAndIntegrityIT.java:52` (`shouldMigrateAll19TablesAndRequiredIndexes`): `expected: <6> but was: <7>` (stale count assertion from prior to V7 addition).
  3. `apps/workers/.../WorkerReferencePersistenceIT.java:307` (`insertPendingJob` helper): `INSERT INTO analysis_jobs (repository_id, pull_request_id, ...)` fails with `BadSqlGrammarException` because V4 `analysis_jobs` has `target_sha NOT NULL` and no `pull_request_id` column.

These three pre-existing integration tests outside P0.1/P0.2 scope were left untouched rather than altering existing assertions without authorization.

---

## 9. Remaining Open Blockers / Next Milestone

1. **Private GitHub Repository Cloning (P0.3 candidate):** Implement `GitHubAppCredentialProvider` bridging `repositories.installation_id` / `github_installations.github_installation_id` with `GitHubAppClient` token minting so `apps/workers` can clone private repositories.
2. **Pre-existing Integration Test Cleanup:** Repair the 3 pre-existing integration test defects noted in Section 8 so full `.\mvnw.cmd clean verify -T 1C` returns `BUILD SUCCESS` across all 7 modules cleanly.
3. **Downstream PR Review Features (Later Milestones):** GitHub App installation webhook persistence/resync (`github_installations`), PR diff calculation & `pull_request_files` population, graph blast-radius traversal, embeddings generation (`embedding_models` / `code_embeddings`), AI reasoning + grounded `review_findings` persistence, and GitHub PR review comment publishing.
