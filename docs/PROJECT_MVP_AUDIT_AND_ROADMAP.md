# Quill — Comprehensive End-to-End Codebase Audit, Gap Analysis & MVP Roadmap

**Audit Date:** 2026-12-20  
**Scope Inspected:** Full monorepo (`apps/backend`, `apps/workers`, `engines/code-indexer`, `engines/dependency-graph`, `engines/hybrid-retrieval`, `engines/review-engine`, `apps/frontend`, Flyway migrations `V1`–`V7`, Docker/environment setup, and test suites).  
**Status Snapshot:** Commit `23f0bdc` (`main`)

---

## 1. Executive Summary: Where Quill Stands Today

Quill has built a **strong deterministic code-intelligence & infrastructure foundation** through Phase 2E.3:
- **Infrastructure & Persistence:** Docker Compose (`pgvector/pgvector:pg17` + `redis:7-alpine`), 20-table PostgreSQL schema across Flyway `V1`–`V7` with strict version-scoped composite foreign keys, pgvector HNSW (`1536`-d) and GIN full-text indexes, and durable database-backed job leasing/heartbeats.
- **GitHub Onboarding & Webhook Ingestion:** Real HMAC-SHA256 webhook verification (`POST /api/webhooks/github`), idempotent PR revision creation (`pull_requests` + `pull_request_revisions`), and GitHub App installation/repo selection APIs (`GET /api/v1/github/*`).
- **Deterministic Java Parsing & Cross-File Graph Construction:** Bounded workspace acquisition with JGit & SSRF checks, deterministic file scanning/hashing, Tree-sitter Java 21 AST extraction (`quill-java-sym-v1`), reference candidate extraction, cross-file resolution (`symbol_references`), and version-scoped `dependency_edges` persistence.
- **Frontend UI & Landing Showcase:** Dark-first Next.js 16 / React 19 UI with landing experience (`/`) and live-wired workspace shells (`/app`, `/app/repositories`, `/app/pr`, `/app/pr/[id]`, `/connect`, `/settings`).

**However, Quill is NOT yet a functional end-to-end MVP for a customer.** Today:
1. **The repository onboarding job pipeline crashes in workers:** Selecting repositories on `/connect` creates `INDEX_REPOSITORY` jobs, which `WorkerJobExecutor` explicitly rejects with `UnsupportedOperationException`.
2. **Private repositories cannot be cloned:** `apps/workers` uses `UnauthenticatedGitCredentialProvider` and has no access to GitHub App installation tokens.
3. **Opening any live PR detail page fails with HTTP 500:** `PullRequestReadJdbcRepository.loadFindings` queries nonexistent columns (`rf.file_id` and `rf.explanation`) against `V5` `review_findings` (`file_path`, `body`).
4. **Repository indexing status never becomes `READY`:** `apps/workers` leaves `repository_versions.index_status` stuck at `'INDEXING'` (or `'PENDING'` from backend) and never populates `indexed_at`.
5. **The core PR review product features are not yet wired or implemented:**
   - Base-vs-head PR diffing (`pull_request_files`) is unimplemented.
   - `BlastRadiusAnalyzer` is an empty interface (`dependency_edges` are written by workers but never queried).
   - `engines/hybrid-retrieval` (`code_chunks`, `code_embeddings`, pgvector/FTS/RRF) and `engines/review-engine` (`ReasoningModelClient`, guardrails, LLM review, citation gating, `review_findings`, `finding_evidence`) are 100% Phase 0 skeleton models/interfaces.
   - `scip-java` integration is completely unimplemented (`scip_symbol` is always `NULL`).
   - Posting review comments/checks back to GitHub does not exist.
   - `BlastRadiusGraph.tsx` on the frontend is orphaned dead code (not rendered on `/app/pr/[id]`).
6. **Authentication, RBAC, and Settings persistence do not exist:** All API read/select security relies on a local flag (`quill.api.public-read-enabled=true`), `"Sign in"` links straight to `/app`, and `/settings` stores preferences only in browser heap memory.

---

## 2. Customer End-to-End Journey Audit

Tracing what happens right now if a customer tries to use Quill for the first time:

| Customer Step | Expected MVP Behavior | Actual Observed Behavior Today | Status |
|---|---|---|---|
| **1. Visit Landing Page (`/`)** | Understand product, launch workspace, connect GitHub | Renders cleanly with interactive demos, `QuillWordmark`, `ShaderCard`, `GhostType`, `FlexCarousel`; `"Sign in"` links straight to `/app` without auth | **Works (Auth Missing)** |
| **2. Sign In & Tenant Isolation** | Authenticate via GitHub OAuth; isolate user's repos & installations | Zero user login/session/JWT; `users` and `repository_connections` tables never written/read; any caller can access any `installationId` when `public-read-enabled=true` | **Missing** |
| **3. Install GitHub App (`/connect`)** | Install `quill-dev-local`, choose repos, enqueue baseline indexing | Status, install URL, HMAC callback, repo listing (<=100 repos), and selection **work against real GitHub & DB**, EXCEPT **`INDEX_REPOSITORY` jobs fail in workers** (`UnsupportedOperationException`) | **Partially Broken** |
| **4. Clone & Index Selected Repo** | Clone public or private repo, index files/AST/symbols/edges/chunks/embeddings, mark `READY` | Only public repos can clone (`UnauthenticatedGitCredentialProvider`); `INDEX_REPOSITORY` never executes; `ANALYZE_PR` indexes Tree-sitter Java only and never sets `index_status = 'READY'` | **Broken** |
| **5. Browse Repository Code Intel (`/app/repositories`)** | See repos, files, symbols, dependency graph, branches, trigger re-index | Repo list, search, pagination, and reference status bar **work** (but `lastIndexedAt` stays null because `READY` is never set; no repo detail view, no files/symbols/graph explorer, no re-index button, no polling) | **Partial** |
| **6. Open/Update PR on GitHub (Webhook)** | Receive webhook, map changed files/symbols, run analysis job | `POST /api/webhooks/github` HMAC check, delivery idempotency, `pull_requests`, `pull_request_revisions`, and `ANALYZE_PR` job enqueueing **work** (requires public tunnel URL like ngrok locally; `push`/`installation` events ignored) | **Works (Local Tunnel Needed for Live Webhooks)** |
| **7. Run PR Impact & Review Pipeline** | Diff `baseSha..headSha`, traverse blast radius, retrieve hybrid context, run guardrails + AI, verify citations, persist findings | Runs **full-repo** Tree-sitter AST + reference resolution + `dependency_edges` upsert ONLY. Does **not** diff PRs, query blast radius, chunk/embed code, run guardrails, call AI, or write `review_findings`/`finding_evidence` | **Incomplete (Phase 2E Only)** |
| **8. Inspect PR Review & Graph (`/app/pr/[id]`)** | View PR status, React Flow blast-radius graph, diff hunks, findings, evidence citations | **Crashes with HTTP 500** (`PullRequestReadJdbcRepository.loadFindings` SQL error) for any PR with a revision; `BlastRadiusGraph.tsx` is dead code; diff & evidence views missing; no polling | **Broken** |
| **9. Publish Comments Back to GitHub** | Post evidence-backed PR review comments / Check Run summary on GitHub | Completely unimplemented (`review_findings.published_to_github` never set; no PR comment/check API calls in backend or workers) | **Missing** |
| **10. Configure Guardrails (`/settings`)** | Save severity thresholds, deterministic rules, ignored paths per repo/org | Stores changes only in JS RAM (`MockQuillApiClient`/`HttpQuillApiClient` heap field); resets on page refresh; backend/workers never read settings | **Mock Only** |

---

## 3. Critical Blockers & Bugs (Observed in Code)

### Blocker 1 — `GET /api/v1/pull-requests/{id}` Crashes with PostgreSQL SQL Error (HTTP 500)
- **File:** [PullRequestReadJdbcRepository.java](file:///C:/Users/rehan/Quill/apps/backend/src/main/java/dev/quill/backend/persistence/jdbc/PullRequestReadJdbcRepository.java#L255-L282)
- **Schema:** [V5__review_findings_and_evidence.sql](file:///C:/Users/rehan/Quill/apps/backend/src/main/resources/db/migration/V5__review_findings_and_evidence.sql#L5-L23)
- **Details:** `loadFindings(UUID revisionId)` executes:
  ```sql
  SELECT rf.id, rf.severity, rf.source, rf.category, f.file_path,
         rf.start_line, rf.end_line, rf.title, rf.explanation, ...
  FROM review_findings rf
  JOIN files f ON f.id = rf.file_id
  ```
  `review_findings` has **no `file_id` column** (`rf.file_path TEXT NOT NULL` lives directly on `review_findings`) and **no `explanation` column** (the column is `rf.body TEXT NOT NULL`). Any call to `GET /api/v1/pull-requests/{id}` on a PR with a non-null `latest_revision_id` throws `BadSqlGrammarException` (HTTP `500`).
- **Why tests missed it:** `PullRequestReadControllerTest` mocks `PullRequestReadJdbcRepository`, and there is no `*IT` testing `PullRequestReadJdbcRepository` against PostgreSQL.

### Blocker 2 — `INDEX_REPOSITORY` Jobs Queued by Onboarding Always Fail in Workers
- **Producer:** [GitHubIntegrationService.java](file:///C:/Users/rehan/Quill/apps/backend/src/main/java/dev/quill/backend/github/GitHubIntegrationService.java#L199-L224) inserts `job_type = 'INDEX_REPOSITORY'`.
- **Consumer:** [WorkerJobExecutor.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/execution/WorkerJobExecutor.java#L115-L121) dispatches only `"ANALYZE_PR"` and throws `UnsupportedOperationException("Unsupported jobType in Phase 1E: " + job.jobType())`.
- **Claim Query:** [WorkerJobRepository.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/persistence/WorkerJobRepository.java#L39-L77,L140-L155) has no `job_type` filter, so workers claim `INDEX_REPOSITORY`, fail 3 times with backoff, and permanently mark the job `FAILED` while `repository_versions.index_status` remains `'PENDING'`.

### Blocker 3 — Private GitHub Repositories Cannot Be Cloned by Workers
- **Backend:** [GitHubAppClient.java](file:///C:/Users/rehan/Quill/apps/backend/src/main/java/dev/quill/backend/github/GitHubAppClient.java#L215-L227) keeps `createInstallationAccessToken(long)` `private` and only uses it during API metadata calls.
- **Workers:** [WorkspaceConfiguration.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/ingestion/WorkspaceConfiguration.java#L49-L51,L137-L144) wires `UnauthenticatedGitCredentialProvider` and resolves `"https://github.com/" + fullName + ".git"`.
- **Impact:** Any private repository fails JGit clone/fetch with `RepositoryIngestionException(AUTHENTICATION_FAILED)` (non-retryable `FAILED`).

### Blocker 4 — `repository_versions.index_status` Is Never Transitioned to `READY` / `PARTIAL` / `FAILED`
- [WorkerFileInventoryRepository.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/persistence/WorkerFileInventoryRepository.java#L26-L38) inserts `'INDEXING'`, and nothing in `apps/workers` ever updates `index_status` to `'READY'`, `'PARTIAL'`, or `'FAILED'` or populates `indexed_at`.
- **Impact:** [RepositoryReadJdbcRepository.java](file:///C:/Users/rehan/Quill/apps/backend/src/main/java/dev/quill/backend/persistence/jdbc/RepositoryReadJdbcRepository.java#L51) (`WHERE rv.index_status = 'READY'`) never finds a completed index timestamp (`lastIndexedAt` is always `null`), and UI badges stay stuck on `INDEXING` or `PENDING`.

### Blocker 5 — `BlastRadiusGraph` UI Component Is Orphaned Dead Code
- [BlastRadiusGraph.tsx](file:///C:/Users/rehan/Quill/apps/frontend/src/components/graph/BlastRadiusGraph.tsx) is never imported anywhere in `src/`.
- [PullRequestDetailPage](file:///C:/Users/rehan/Quill/apps/frontend/src/app/app/pr/[id]/page.tsx) does not render the React Flow graph in either live mode or demo mode, and `PullRequestDetailDto` has no graph node/edge payload.

### Blocker 6 — Integration Test Schema Check Is Stale (`V7` vs Expected 6 Migrations)
- [SchemaMigrationAndIntegrityIT.java](file:///C:/Users/rehan/Quill/apps/backend/src/test/java/dev/quill/backend/persistence/SchemaMigrationAndIntegrityIT.java#L41-L52) still checks only the 19 `V1`–`V5` tables (omitting `V7` `symbol_references`) and asserts `assertEquals(6, flywayCount)`, which conflicts with the 7 migrations currently under `db/migration/V1`–`V7`.

---

## 4. Layer-by-Layer Audit & Inventory

### 4.1 Database Schema (`apps/backend/src/main/resources/db/migration/V1`–`V7`)

20 tables exist (`19` in `V1`–`V5` + `symbol_references` in `V7`) with `pgvector` (`vector`), GIN FTS (`code_chunks.search_vector`), HNSW (`idx_code_embeddings_hnsw_1536` for `dim = 1536 AND status = 'INDEXED'`), and composite FK isolation.

| Table | Production Writers (`src/main`) | Production Readers (`src/main`) | Gap Summary |
|---|---|---|---|
| `users` (`V1`) | **None** (`UserJpaRepository` unused) | **None** | No auth/OAuth user persistence |
| `github_installations` (`V1`) | `GitHubIntegrationService` | `GitHubIntegrationService`, `GitHubWebhookService` | `installed_by_user_id` always `NULL`; installation webhook suspend/delete unhandled |
| `repositories` (`V1`) | `GitHubIntegrationService` | `RepositoryRead*`, `PullRequestRead*`, `GitHub*`, `WorkerJobRepository` | No disconnect/pause/delete UI/API |
| `repository_connections` (`V1`) | **None** (`RepositoryConnectionJpaRepository` unused) | **None** | No RBAC / per-user repo permissions |
| `repository_versions` (`V2`) | `GitHubIntegrationService`, `WorkerFileInventoryRepository` | `RepositoryReadJdbcRepository`, `PullRequestReadJdbcRepository` | Never transitioned to `READY`/`PARTIAL`/`FAILED` by workers |
| `repository_branches` (`V2`) | **None** | **None** | No `push`/branch tracking or branch switcher |
| `files` (`V2`) | `WorkerFileInventoryRepository` | `RepositoryRead*`, `PullRequestRead*`, workers | No file browser API; only `INDEXABLE` files stored |
| `symbols` (`V2`, `V6`) | `WorkerSymbolPersistenceRepository` | `RepositoryRead*`, `PullRequestRead*`, workers | `scip_symbol` always `NULL`; only Java parsed; `MODULE` mapped to `CLASS` on worker read-back |
| `dependency_edges` (`V2`) | `WorkerReferencePersistenceRepository` | **None** | Written by workers (`CALLS`, `EXTENDS`, `IMPLEMENTS`, `DEPENDS_ON`), never queried by backend or `BlastRadiusAnalyzer` |
| `code_chunks` (`V3`) | **None** (`CodeIntelligenceJdbcRepository` unused in `main`) | **None** | No AST/code chunker in workers or `hybrid-retrieval` |
| `embedding_models` (`V3`) | **None** (`EmbeddingJdbcRepository` unused in `main`) | **None** | No embedding model registration/activation flow |
| `code_embeddings` (`V3`) | **None** (`EmbeddingJdbcRepository` unused in `main`) | **None** | No embedding client or vector query in workers/backend |
| `webhook_deliveries` (`V4`) | `WebhookDeliveryJdbcRepository` | **None** (`ON CONFLICT` idempotency only) | Rollback bug drops `FAILED` audit rows; no webhook delivery log UI/API |
| `pull_requests` (`V4`) | `GitHubWebhookService` | `GitHubWebhookService`, `PullRequestRead*`, workers | No manual PR trigger or filtering by repo/state |
| `pull_request_revisions` (`V4`) | `GitHubWebhookService` | `GitHubWebhookService`, `PullRequestRead*`, workers | Historical revisions/findings unexposed via API |
| `pull_request_files` (`V4`) | **None** | **None** | Base-vs-head Git diff hunks never persisted or served |
| `analysis_jobs` (`V4`) | `GitHubIntegrationService`, `GitHubWebhookService`, `RedisJobNotifier`, `Worker*` | `PullRequestReadJdbcRepository`, `WorkerJobRepository` | `INDEX_REPOSITORY` crashes workers; no job status API |
| `review_findings` (`V5`) | **None** | `PullRequestReadJdbcRepository` (`loadFindings` SQL broken) | `review-engine` unimplemented; `loadFindings` references wrong columns; `ON DELETE RESTRICT` to `repository_versions` needs lifecycle cleanup later |
| `finding_evidence` (`V5`) | **None** | **None** | No evidence excerpt persistence or API |
| `symbol_references` (`V7`) | `WorkerReferencePersistenceRepository` | `RepositoryRead*`, `PullRequestRead*` (counts only) | Detailed per-file/unresolved diagnostics not exposed via API |

*Note on dead persistence classes in `apps/backend/src/main`*: `CodeIntelligenceJdbcRepository`, `EmbeddingJdbcRepository`, `UserJpaRepository`, `RepositoryConnectionJpaRepository`, and `AnalysisJobJdbcRepository` worker-facing methods (`claimNextJob`, `renewLease`, `markCompleted`, `recordFailure`, `findUnenqueuedPendingJobIds`) are only invoked in tests (`*IT`), not in `src/main` runtime flows.

---

### 4.2 Backend (`apps/backend`)

- **Implemented Endpoints (9 total across 4 controllers):**
  - `GET /api/v1/repositories` (`RepositoryReadController`)
  - `GET /api/v1/pull-requests` (`PullRequestReadController`)
  - `GET /api/v1/pull-requests/{id}` (`PullRequestReadController` — SQL 500 bug when revision present)
  - `GET /api/v1/github/status`, `GET /api/v1/github/install-url`, `GET /api/v1/github/callback`, `GET /api/v1/github/installations/{installationId}/repositories`, `POST /api/v1/github/installations/{installationId}/repositories/select` (`GitHubIntegrationController`)
  - `POST /api/webhooks/github` (`GitHubWebhookController`)
- **Bugs & Edge Cases Found:**
  1. **SQL 500 in `PullRequestReadJdbcRepository.loadFindings`:** queries `rf.file_id` and `rf.explanation` instead of `rf.file_path` and `rf.body`.
  2. **Webhook Error Audit Lost on Rollback (`GitHubWebhookService.java:111-114, 149-153`):** Calling `updateDeliveryOutcome(..., "FAILED", ...)` before throwing `IllegalArgumentException` inside `@Transactional processWebhook` rolls back both the `FAILED` status update and initial delivery row.
  3. **Webhook `closed` Event Mislabels Delivery (`GitHubWebhookService.java`):** Sets `webhook_deliveries.status = 'ENQUEUED'` on `pull_request.closed` even though no job is queued.
  4. **Duplicate Job on PR Title Edit (`GitHubWebhookService.java:203`):** `edited` webhook after a completed `ANALYZE_PR` creates a redundant `ANALYZE_PR` job because `uq_analysis_jobs_active_idempotency` only prevents duplicate `PENDING`/`RUNNING` jobs.
  5. **Unsupported Webhook Events:** `push`, `installation`, and `installation_repositories` webhooks are marked `IGNORED`, so pushed commits never trigger `INDEX_REPOSITORY`, and app uninstallations/repo removals on GitHub go out of sync with DB.
  6. **Blocking External GitHub API Calls Inside `@Transactional` (`GitHubIntegrationService.java:94-225`):** Holds HikariCP database connections (`maximum-pool-size: 10`) open while executing `1 + 2N` sequential synchronous GitHub HTTP requests; also drops HTTP error response bodies (`GitHubAppClient.java:244`).
  7. **GitHub API Edge Cases (`GitHubAppClient.java`):**
     - `listInstallationRepositories` (`line 185`) requests `?per_page=100` with no pagination loop (installations >100 repos truncate silently).
     - `fetchBranchHeadSha` (`line 206`) uses `URLEncoder.encode(branch, UTF_8)` which turns `/` into `%2F` on branch names like `release/1.0`.
     - `loadPkcs8PrivateKey` (`lines 299-306`) requires PKCS#8 (`BEGIN PRIVATE KEY`), rejecting raw GitHub PKCS#1 `.pem` downloads unless converted, and re-parses the PEM file on every JWT call.
     - Mixes Jackson 2 (`com.fasterxml.jackson.databind.*`) in `GitHubAppClient` with Jackson 3 (`tools.jackson.databind.*`) in `GitHubWebhookService`.
  8. **OAuth/Install State Key Issues (`GitHubAppClient.java:82-89, 126-163`):** Reuses `GITHUB_WEBHOOK_SECRET` (or generates an ephemeral random key per startup if unset), is not bound to user/session/installation, is replayable within 600s, and `setup_action` in `handleCallback` is appended unencoded.
- **Security Gaps:**
  - `SecurityConfig.java:37-49` denies all `/api/v1/**` when `quill.api.public-read-enabled=false` (default), and exposes mutating `POST /api/v1/github/installations/*/repositories/select` unauthenticated when `true`.
  - No `UserDetailsService` or auth filter exists, emitting Spring Security's dev generated-password warning at startup.
  - Hardcoded fallback password `change_me_local_dev_only` in `application.yml:14`.
- **Missing API Endpoints:**
  - Auth/user session (`/api/v1/auth/*` or GitHub OAuth user login + `/api/v1/me`)
  - Repo detail (`GET /api/v1/repositories/{id}`), repo disconnect/delete, manual re-index (`POST /api/v1/repositories/{id}/index`), branch list
  - Files (`GET /api/v1/repositories/{id}/versions/{vId}/files`), symbols & AST browser, unresolved/ambiguous references explorer
  - Blast-radius dependency graph (`GET /api/v1/pull-requests/{id}/graph` or symbol impact API)
  - PR changed files/diff (`pull_request_files`), finding evidence (`finding_evidence`), manual PR analysis/re-run, PR list filtering (`repositoryId`, `state`, `q`)
  - Job polling / status endpoint (`GET /api/v1/jobs/{id}`)
  - Guardrail settings CRUD (`GET`/`PUT /api/v1/settings` or per-repo config)
  - Internal/shared GitHub installation token provider or worker integration for private git clones

---

### 4.3 Workers (`apps/workers`)

- **What Actually Runs Today (`AnalyzePrPlaceholderHandler`):**
  1. `RepositoryIngestionService`: acquires workspace lock (`FileChannelWorkspaceLockProvider` + in-JVM `Semaphore`), clones/fetches via JGit, checks `baseSha` presence, hard-resets working tree to `headSha`.
  2. `FileDiscoveryService`: scans all indexable files, hashes SHA-256, persists `files` and `repository_versions` (`'INDEXING'`).
  3. `JavaAstExtractionService` + `PersistingJavaAstChunkConsumer`: parses Java files via Tree-sitter in bounded parallel chunks of `100` (`2s` file timeout, `64` depth, `2000` decls/file) and persists `symbols`.
  4. `WorkerReferenceResolutionService`: loads all version symbols into `VersionSymbolIndex`, resolves 10 reference kinds deterministically across files, persists `symbol_references` and deduplicated `dependency_edges` (`CALLS`, `EXTENDS`, `IMPLEMENTS`, `DEPENDS_ON`).
- **Critical Gaps & Reliability Bugs in `apps/workers`:**
  1. **No `INDEX_REPOSITORY` handler:** `WorkerJobExecutor` crashes on `INDEX_REPOSITORY` jobs.
  2. **Private repo clone fails:** `UnauthenticatedGitCredentialProvider` cannot clone private GitHub repositories.
  3. **`repository_versions.index_status` never updated to `READY`/`PARTIAL`/`FAILED`:** Even after `AnalyzePrPlaceholderHandler` completes cleanly, `index_status` remains `'INDEXING'` and `indexed_at` remains `NULL`. `AstExtractionSummary` partial failures (`failedCount`, `resourceLimitedCount`, `cancelledCount`) are logged and ignored.
  4. **Silent Heartbeat Cancellation Risk (`WorkerJobExecutor.java:61-66`):** The `scheduleAtFixedRate` heartbeat lambda has no `try/catch`; a single transient HikariCP/JDBC error terminates all future lease renewals silently, letting a long indexing job expire its `300s` lease while still running. Also ignores `renewLease` returning `false` and passes no `BatchCancellationToken` to abort lost-ownership jobs.
  5. **Memory Scaling Bottleneck (`AnalyzePrPlaceholderHandler.java:57, 65-69`):** Accumulates all `ExtractedFileReferences` across the entire repository in an in-memory `ArrayList` and runs reference resolution + DB persistence in one pass; `WorkerSymbolPersistenceRepository.loadVersionSymbols` also loads every symbol in the repository into heap.
  6. **Zero Incremental Diffing / Always Full-Repo Parse:** Never inspects `baseSha -> headSha` diff, never populates `pull_request_files`, and re-scans/re-parses the entire repository on every PR commit.
  7. **Unused Engine Capabilities:** `quill-hybrid-retrieval` and `quill-review-engine` are in `apps/workers/pom.xml` with zero imports; `code_chunks`, `code_embeddings`, `review_findings`, `finding_evidence`, and GitHub comment publishing are completely unimplemented.
  8. **Unused Config & Workspace Cleanup (`application.yml:43`):** `quill.workspace.cleanup-enabled` is never read; `RepositoryWorkspaceManager.cleanupWorkspace` / `cleanupAbandonedWorkspaces` have zero production callers, and `.lock` files accumulate.
  9. **JGit HTTP Redirect SSRF Gap:** `RemoteRepositoryValidator` blocks direct private IPs and localhost/metadata CIDRs, but `JGitRepositoryClient` does not disable or re-validate HTTP redirects (`301`/`302`/`307`/`308`). (Also DNS rebinding TOCTOU between validation and socket connect; currently bounded because `RemoteUrlResolver` pins host to `github.com`.)

---

### 4.4 Core Engines (`engines/*`)

1. **`engines/code-indexer` (Mature syntax + Git layer; missing SCIP, diffing, chunking):**
   - *Implemented:* `JGitRepositoryClient`, `RemoteRepositoryValidator`, `WorkspacePathGuard`, `FileChannelWorkspaceLockProvider`, `RepositoryWorkspaceManager`, `RepositoryFileScanner` (`.gitignore`, 35 languages, streaming SHA-256), `TreeSitterJavaAstParser` (`tree-sitter-ng 0.26.3`, `tree-sitter-java 0.23.5`), `JavaBatchAstExtractor`, `JavaSymbolIdentityGenerator` (`quill-java-sym-v1`), `AstToSemanticSymbolMapper`, `TreeSitterJavaReferenceVisitor` (10 reference kinds, attribution statuses, spans).
   - *Missing:*
     - Zero `scip-java` invocation or SCIP protobuf ingestion (`IndexedSymbol.scipSymbol` unused).
     - Zero Git base-vs-head diff parser / changed-hunk extractor.
     - Zero AST-aware `code_chunks` builder / token counter.
     - Zero `RepositoryIndexer` implementation; non-Java language parsers not implemented.
     - AST edge cases: `record` components and `enum_constant`s not emitted as fields/accessors; `package-info.java`/`module-info.java` ignored; bare unqualified field identifier reads (`FIELD_ACCESS`), anonymous/local classes (`local_class`), typed `try-with-resources`/lambda params, and `METHOD_REF` arities are omitted or partially handled; binary NUL-byte check only scans the first `8192` bytes (`FileContentHasher.java:53-55`).

2. **`engines/dependency-graph` (Resolution done; blast-radius traversal completely missing):**
   - *Implemented:* `DependencyEdge`, `DependencyEdgeType`, `VersionSymbolIndex`, `ImportScope`, `TypeResolver` (FQN > enclosing > explicit > same-package > wildcard > `java.lang`), `MemberResolver`, `DeterministicReferenceResolver` (`RESOLVED`, `UNRESOLVED`, `AMBIGUOUS`, `EXTERNAL`, `UNSUPPORTED`).
   - *Missing:*
     - **`BlastRadiusAnalyzer` interface has zero implementations.**
     - No BFS/DFS or PostgreSQL recursive CTE multi-hop reverse-dependency traversal, no hop limits/scoring, no `TESTS` or `IMPORTS` edge synthesis.
     - No SCIP inheritance/override graph integration (`MemberResolver.resolveSuperTypes` walks `extendsTypes()` only, ignoring `implementsTypes()`, local variable type inference, and non-constructor `Type::m` method references).
     - No incremental edge invalidation.

3. **`engines/hybrid-retrieval` (100% Phase 0 Skeleton):**
   - Only `HybridRetriever` interface (zero implementations), `CodeChunk` record (missing raw text/score/embedding fields), `RetrievalQuery` record, and 2 unit tests (`RetrievalQueryTest`).
   - Missing: AST chunker, embedding provider client (OpenAI / provider-independent adapter), pgvector cosine search, Postgres FTS GIN search, Reciprocal Rank Fusion (RRF), graph-neighbor expansion, and `maxContextTokens` budget packer.

4. **`engines/review-engine` (100% Phase 0 Skeleton):**
   - Only `ReasoningModelClient` interface (zero implementations), `FindingSeverity` enum, `ReviewFinding` record, and 2 unit tests (`ReviewFindingTest`).
   - Missing: PR diff-to-symbol mapper, deterministic guardrail checks (breaking signature changes, un-updated callers, missing tests, Spring `@Transactional` / framework pitfalls), LLM client implementations + structured output parsing + prompt-injection delimiters, citation/evidence verification gate (`finding_evidence`), review synthesis/deduplication, and GitHub review formatting.

---

### 4.5 Frontend (`apps/frontend`)

- **Routes & Integration Reality:**
  - **`/`** (`src/app/page.tsx`): Rich Apple/Linear-inspired landing showcase (`TechText` `QuillWordmark`, interactive `HeroDotWaveCanvas`, `ProductDeckShowcase`, `GhostType`, per-vibe `ShaderCard`s, `QuillWorkflowShowcase`, `QuillRoadmapShowcase`, `FlexCarousel`). Note: `"Built for the future"` / `"Open Workspace"` / `"Connect GitHub"` work cleanly; showcase data is curated demo code. Notice `Apps/frontend/.env.local` has no checked-in `.env.example` template in `apps/frontend/`.
  - **`/connect`** (`src/app/connect/page.tsx`): Real GitHub App install flow (`/status`, `/install-url`, callback, repo list, `/select`). Gaps: brief `"No repositories accessible"` flash while initial `loadingRepos` fetch runs (`loadingRepos` starts `false`); cannot disconnect/unselect repos; ignores `setup_action=request`; no job progress polling after queuing; Demo mode wrongly warns user to edit backend `.env`.
  - **`/app`** (`src/app/app/page.tsx`): Real `/api/v1/repositories` & `/api/v1/pull-requests` calls. Gaps: stats (`Indexed`, `Indexing`, `Needs attention`) only aggregate the first 12 fetched items instead of total server counts (`repoPage.totalItems`); repo rows link to `/app/repositories` instead of a specific repo page; no auto-polling.
  - **`/app/repositories`** (`src/app/app/repositories/page.tsx`): Real paginated search + language/reference resolution summary bar. Gaps: rows not clickable (no `/app/repositories/[id]`), no file/symbol/edge explorer, no re-index trigger, no branch selector, no delete/pause action, no live indexing polling, `lastIndexedAt` always blank (`index_status` never set to `READY`).
  - **`/app/pr`** (`src/app/app/pr/page.tsx`): Real PR list (`page=0, size=20`). Gaps: discards pagination (`totalPages` >20 unreachable), no search/filter, ignores `findingsCount` and `updatedAt` already returned by backend, no manual PR analyze form/button.
  - **`/app/pr/[id]`** (`src/app/app/pr/[id]/page.tsx`): **Hits backend HTTP 500 bug** on live PRs with revisions. Additionally: `BlastRadiusGraph.tsx` is **unused dead code**; live UI discards `source`, `category`, `suggestedFix`, and `confidence` from DTO; Demo mode ignores graph nodes/edges, stages, evidence, and only defines `pr-418` (`pr-415`/`pr-412` 404 in demo mode); no diff viewer (`pull_request_files`), no evidence viewer (`finding_evidence`), no job progress polling.
  - **`/settings`** (`src/app/settings/page.tsx`): Reads/writes only to heap RAM in `quillClient.ts`; resets on refresh; copy still mentions `"Phase 1F"`; no UI toggle for Demo vs Live.
- **UI/Resilience Gaps:**
  - **Mobile header overflow (`AppShell.tsx:100-156`):** `< md` viewports squeeze brand mark + 5 text nav links + status badge on one non-wrapping header row.
  - **AppShell remounts** on every workspace navigation (`Dock` & health check re-run instead of sharing a Next.js `(workspace)/layout.tsx`; desktop `Dock` also never highlights active route; mobile `/app/pr/[id]` fails exact match on `/app/pr`).
  - **No `not-found.tsx` / `error.tsx` / `global-error.tsx`** route boundaries under `apps/frontend/src/app/`.
  - **Env baking:** `NEXT_PUBLIC_API_BASE_URL` and `NEXT_PUBLIC_QUILL_DEMO_MODE` are baked at build time in `next build` unless fetched/configured cleanly; `apps/frontend/.env.example` does not exist.
  - **Unused components in `src/components/`:** `BlastRadiusGraph.tsx`, `Aurora.tsx`, `CountUp.tsx`, `SpotlightCard.tsx`, `TextType.tsx`.

---

## 5. Known Test & Documentation Gaps

### Test Blind Spots
1. **`SchemaMigrationAndIntegrityIT.java:41-52`**: Asserts `flywayCount == 6` and 19 tables, out of sync with `V7__symbol_references_and_resolution_evidence.sql`.
2. **Missing `PullRequestReadJdbcRepositoryIT`**: No Testcontainers Postgres test executes `PullRequestReadJdbcRepository`, allowing the `rf.file_id` / `rf.explanation` SQL crash to pass Maven `verify`.
3. **Frontend test flaws (`quill-repository-integration.test.tsx:217-227`)**: `PullRequestDetailPage` retry test calls `rerender` without changing hook dependencies (doesn't actually trigger a second fetch); `BlastRadiusGraph` has no integration test on `/app/pr/[id]`; several `act(...)` warnings appear in Vitest output.

### Documentation & Config Drift
- Root `README.md`, `apps/frontend/README.md`, `docs/README.md`, `engines/*/README.md` still describe Phase 0/1B (`Vite + React Router`, "not yet implemented").
- Root `.env.example` still lists Vite defaults (`FRONTEND_PORT=5173`, `CORS_ALLOWED_ORIGINS=http://localhost:5173`, `BACKEND_PORT=8080`, `POSTGRES_PORT=5432`, POSIX `/tmp/quill-sandboxes`), lacks `QUILL_API_ALLOWED_ORIGINS` and `QUILL_API_PUBLIC_READ_ENABLED`, whereas `apps/frontend/.env.example` does not exist at all.
- `docker-compose.yml` only starts `postgres` and `redis` (no `backend`, `workers`, or `frontend` production/local profile definitions yet).

---

## 6. Prioritized Roadmap to First Customer MVP

### Phase P0 — Repair Broken End-to-End Loops (Immediate Fixes)
1. **Fix `PullRequestReadJdbcRepository.loadFindings` SQL** (`rf.file_path`, `rf.body`, drop bogus `JOIN files` on `rf.file_id`) + add `PullRequestReadJdbcRepositoryIT` against PostgreSQL.
2. **Implement `INDEX_REPOSITORY` handler in `apps/workers`** (`IndexRepositoryHandler` + clean `JobHandler` registry in `WorkerJobExecutor`) running ingestion -> file discovery -> AST extraction -> symbol persistence -> reference/edge resolution, and transition `repository_versions.index_status` cleanly to `'READY'` / `'PARTIAL'` / `'FAILED'` + `indexed_at = now()` on both `INDEX_REPOSITORY` and `ANALYZE_PR`.
3. **Wire GitHub App installation token cloning for private repositories:** Create a `GitCredentialProvider` in `apps/workers` (or token-minting mechanism using `GitHubAppClient` JWT + `installation_id` lookup) so private repositories clone and fetch cleanly; accept both PKCS#1 and PKCS#8 PEM keys cleanly in `GitHubAppClient`.
4. **Fix Reliability & Test Drift:**
   - Wrap `WorkerJobExecutor` heartbeat lambda in `try/catch` and abort extraction via `BatchCancellationToken` if lease renewal returns `false`.
   - Fix `GitHubWebhookService` `FAILED` delivery audit persistence (`REQUIRES_NEW` or commit before throwing) and `closed` webhook `webhook_deliveries.status` (`PROCESSED`/`IGNORED` instead of `ENQUEUED`).
   - Update `SchemaMigrationAndIntegrityIT` for `V7` (`flywayCount == 7`, 20 tables including `symbol_references`).
   - Add `apps/frontend/.env.example` and align root `.env.example` with port `3000` / `8081` / `55432` and `QUILL_API_ALLOWED_ORIGINS`.

### Phase P1 — Build Core Differentiators (Blast Radius, Diffing, Retrieval & Review Engine)
5. **Base-vs-Head PR Diffing (`engines/code-indexer` + `apps/workers`):**
   - Compute `baseSha..headSha` changed files/patches via JGit `DiffFormatter` and persist `pull_request_files`.
   - Map diff hunks strictly to changed symbols (`symbols.start_line`..`end_line`).
   - Add incremental re-indexing for changed files (reusing cached base/unchanged symbols rather than full-repo re-parsing when possible).
6. **Blast Radius Engine (`engines/dependency-graph`):**
   - Implement `BlastRadiusAnalyzer` using PostgreSQL recursive CTEs on `dependency_edges` (`idx_dependency_edges_reverse` / `forward`) to compute 1-to-N hop callers, overrides, and related tests (`TESTS` edges derived from test files + symbol calls).
   - Add `IMPORTS` edges and `implementsTypes()` interface-override resolution in `MemberResolver`; wire `scip-java` (optional Maven/Gradle invocation with graceful Tree-sitter fallback) to populate `symbols.scip_symbol` and `SCIP` edges.
7. **Hybrid Retrieval Engine (`engines/hybrid-retrieval` + `apps/workers`):**
   - Implement AST-aware `code_chunks` generator and token estimator.
   - Implement provider-independent embedding client (OpenAI `text-embedding-3-small`, `1536`-d) + `embedding_models` activation + `code_embeddings` upsert + content-hash copy-forward reuse (`EmbeddingJdbcRepository`).
   - Implement `HybridRetriever`: pgvector HNSW similarity + PostgreSQL `tsvector` GIN FTS + graph expansion fused via Reciprocal Rank Fusion (RRF) inside `maxContextTokens`.
8. **Deterministic Guardrails, AI Review & Citation Gate (`engines/review-engine` + `apps/workers`):**
   - Implement deterministic checks (breaking signature / un-updated caller mismatches from graph, missing test coverage, Spring `@Transactional` / framework boundary checks).
   - Implement `ReasoningModelClient` (OpenAI / configurable LLM provider) with structured JSON schema output and prompt-injection delimiters.
   - Implement evidence verification gate validating every AI finding against real files, symbols, and spans before persisting `review_findings` (`DETERMINISTIC` / `AI_REASONING`) and `finding_evidence`.
9. **GitHub PR Feedback Publishing (`apps/backend` / `apps/workers`):**
   - Publish summary check-runs and inline diff review comments back to GitHub PRs, updating `review_findings.published_to_github = true`.

### Phase P2 — Complete Customer Dashboard & Interactive UX (`apps/backend` + `apps/frontend`)
10. **Expose Full Intelligence via Backend REST APIs:**
    - `GET /api/v1/repositories/{id}` (versions, branches, files, symbols, reference diagnostics) + `POST /api/v1/repositories/{id}/index` + disconnect/delete (`DELETE /api/v1/repositories/{id}`).
    - `GET /api/v1/pull-requests/{id}/graph` (nodes + edges for React Flow), `/files` (PR diff hunks), `/evidence` (grounded `finding_evidence` excerpts), plus `POST /api/v1/pull-requests/{id}/analyze` (manual re-run), and repo/state filtering on `GET /api/v1/pull-requests`.
    - `GET /api/v1/jobs/{id}` (progress polling endpoint) & persisted `GET`/`PUT /api/v1/settings` (backed by a Flyway V8 `repository_settings` / `guardrail_settings` table).
11. **Wire Real Visualizations & Controls in `apps/frontend`:**
    - Integrate `BlastRadiusGraph.tsx` directly onto `/app/pr/[id]` with live nodes/edges, click-to-inspect findings, code diff hunks, `finding_evidence` excerpts, `suggestedFix`, `confidence`, `source`, and `category`.
    - Build `/app/repositories/[id]` (file tree, symbol index, dependency graph, unresolved/ambiguous references table, branch selector, re-index trigger).
    - Fix `/app/pr` pagination & filters; fix `/app` total vs paginated counter bug; wire `/settings` to real backend persistence; add automatic polling while jobs are `PENDING`/`RUNNING`/`INDEXING`; fix `/connect` initial `loadingRepos` flash and add repo disconnect + webhook sync (`installation`, `installation_repositories`, `push`); fix mobile `AppShell` header overflow and add `not-found.tsx`/`error.tsx` boundaries; move workspace pages under a shared `(workspace)/layout.tsx`.

### Phase P3 — Authentication, Security Hardening & Operations
12. **User Authentication & Multi-Tenant RBAC:**
    - Implement GitHub OAuth login flow creating `users` + `repository_connections` (`OWNER`/`MAINTAINER`/`VIEWER`), backed by HTTP-only session cookies or signed JWTs.
    - Remove `public-read-enabled` bypass on mutating endpoints (`/installations/*/repositories/select`, repo delete, settings update); enforce tenant/installation ownership across all `/api/v1/**` routes; separate `stateSigningKey` cleanly from `GITHUB_WEBHOOK_SECRET`; restrict `HttpClient` redirects in `JGitRepositoryClient` + paginate >100 repos in `GitHubAppClient`.
13. **Operational Readiness:**
    - Handle `push`, `installation`, and `installation_repositories` webhooks cleanly in `GitHubWebhookService`.
    - Enable scheduled workspace disk cleanup (`cleanupAbandonedWorkspaces`) and cap in-memory worker accumulation (stream per-file references directly instead of unbounded `ArrayList`).
    - Add full-stack Dockerfiles / compose profile (`postgres`, `redis`, `backend`, `workers`, `frontend`) and refresh `README.md` / `docs/`.
