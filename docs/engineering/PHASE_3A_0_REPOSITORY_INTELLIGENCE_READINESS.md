# Quill — Phase 3A.0: Repository Intelligence Explorer Readiness Audit & Implementation Plan

**Status:** Audit & Implementation Plan Only (No production code, migrations, or dependencies modified)  
**Date:** 2026-12-21  
**Project Root:** `C:\Users\rehan\Quill`

---

## 1. Current Architecture & Actual Implementation Status

Quill is implemented as a 7-module Java 21 / Spring Boot 4.0.10 Maven monorepo (`quill-parent`, `quill-code-indexer`, `quill-dependency-graph`, `quill-hybrid-retrieval`, `quill-review-engine`, `quill-backend`, `quill-workers`) paired with a Next.js 16.5.1 / React 19.3.1 frontend (`apps/frontend`), PostgreSQL 17.12 (`pgvector 1.0.0`), and Redis `7.4.12`.

### Verified Pipeline Capabilities
- **GitHub Onboarding & Webhook Ingestion (`apps/backend`):**
  - GitHub App onboarding (`GitHubIntegrationController` / `GitHubIntegrationService`) persists installations (`github_installations`), connected repositories (`repositories`), initial snapshots (`repository_versions`), and `INDEX_REPOSITORY` jobs (`analysis_jobs`), notifying Redis (`quill:jobs:notify`).
  - HMAC-SHA256 verified webhooks (`GitHubWebhookController`) persist deliveries (`webhook_deliveries`), PRs (`pull_requests`), immutable PR revisions (`pull_request_revisions`), and `ANALYZE_PR` jobs.
- **Worker Execution & Code Intelligence (`apps/workers` + `engines/*`):**
  - `WorkerJobExecutor` claims `INDEX_REPOSITORY` and `ANALYZE_PR` jobs via `FOR UPDATE SKIP LOCKED`, maintains resilient lease heartbeats, and propagates `BatchCancellationToken` on lease loss.
  - `RepositoryIngestionService` + `GitHubAppCredentialProvider` + `JGitRepositoryClient` authenticate private GitHub repositories via ephemeral RS256-minted installation tokens (`x-access-token`), enforce SSRF/host/redirect checks, and check out exact commit SHAs.
  - `RepositoryIndexingOrchestrator` drives `FileDiscoveryService`, `JavaAstExtractionService` (Tree-sitter Java), `PersistingJavaAstChunkConsumer` (`quill-java-sym-v1` symbols), `WorkerReferenceResolutionService` (`DeterministicReferenceResolver`), and `WorkerReferencePersistenceRepository` (`symbol_references` + deduplicated `dependency_edges`), transitioning `repository_versions.index_status` (`PENDING -> INDEXING -> READY / PARTIAL / FAILED`).
- **Existing Read & Explorer Gaps:**
  - `apps/backend` currently exposes **only** repository list summaries (`GET /api/v1/repositories`) and PR list/detail (`GET /api/v1/pull-requests`, `GET /api/v1/pull-requests/{id}`).
  - **No read endpoints exist** for repository detail, repository version history, indexing jobs, discovered files, symbols, symbol references (with line/column evidence), or dependency graph neighborhoods.
  - Consequently, `/app/repositories` in `apps/frontend` renders summary rows without any link to a repository explorer (`/app/repositories/[id]` does not exist), and `BlastRadiusGraph` is currently wired only to demo/PR mock graph types.

---

## 2. Database Schema Findings (Observed Flyway V1–V7)

Inspected directly against `V1`–`V7` migrations and live PostgreSQL 17 metadata (`20` base tables; Flyway versions `1`–`7`).

### Core Tables & Composite Isolation Invariants

1. **`repositories` (V1):**
   - **Columns:** `id (PK)`, `installation_id (FK -> github_installations ON DELETE RESTRICT)`, `github_repo_id (UNIQUE)`, `owner`, `name`, `full_name (UNIQUE)`, `default_branch`, `primary_language`, `is_private`, `status IN ('ACTIVE','PAUSED','ERROR','ARCHIVED','PENDING_DELETE')`, `marked_for_deletion_at`, `created_at`, `updated_at`.
   - **Indexes:** `idx_repositories_installation_id`, partial `idx_repositories_pending_delete`.

2. **`repository_versions` (V2):**
   - **Columns:** `id (PK)`, `repository_id (FK -> repositories ON DELETE CASCADE)`, `commit_sha VARCHAR(40)`, `index_status IN ('PENDING','INDEXING','READY','PARTIAL','FAILED')`, `indexed_at`, `created_at`.
   - **Constraints/Indexes:** `uq_repository_versions_repo_commit (repository_id, commit_sha)`, composite `uq_repository_versions_id_repo (id, repository_id)`, `idx_repository_versions_repo_status (repository_id, index_status, created_at DESC)`.

3. **`files` (V2):**
   - **Columns:** `id (PK)`, `repository_version_id (FK -> repository_versions ON DELETE CASCADE)`, `file_path`, `previous_path`, `language`, `content_hash (SHA-256)`, `line_count (>=0)`, `is_test`, `created_at`.
   - **Constraints/Indexes:** `uq_files_version_path (repository_version_id, file_path)`, composite `uq_files_id_version (id, repository_version_id)`, `idx_files_content_hash`, `idx_files_version_is_test`.
   - **Behavior Note:** Re-indexing an updated file hash deletes the changed `files` row first so `ON DELETE CASCADE` purges stale downstream symbols, references, and edges.

4. **`symbols` (V2 + V6):**
   - **Columns:** `id (PK)`, `repository_version_id (FK -> repository_versions ON DELETE CASCADE)`, `file_id`, `parent_symbol_id`, `scip_symbol`, `qualified_name`, `simple_name`, `kind IN ('MODULE','CLASS','INTERFACE','ENUM','RECORD','ANNOTATION','METHOD','CONSTRUCTOR','FIELD')`, `visibility`, `signature`, `resolution_source IN ('TREE_SITTER','SCIP','MERGED')`, `start_line (>=1)`, `end_line (>=start_line)`, `is_test`, `created_at`, plus **V6 columns:** `symbol_key`, `identity_version (default 'quill-java-sym-v1')`, `canonical_signature`, `modifiers (TEXT[])`, `annotations (TEXT[])`, `type_parameters (TEXT[])`, `return_type`, `extends_types (TEXT[])`, `implements_types (TEXT[])`, `throws_types (TEXT[])`, `start_byte`, `end_byte`, `extraction_status IN ('PARSED','PARSED_WITH_ERRORS')`.
   - **Constraints/Indexes:** `uq_symbols_id_version (id, repository_version_id)`, `uq_symbols_version_key (repository_version_id, symbol_key)`, composite `fk_symbols_file_version (file_id, repository_version_id)` (`ON DELETE CASCADE`), self-referential composite `fk_symbols_parent_version (parent_symbol_id, repository_version_id)` (`ON DELETE SET NULL (parent_symbol_id)`), `idx_symbols_file_id`, `idx_symbols_file_span`, `idx_symbols_version_qualified`, `idx_symbols_version_simple`, `idx_symbols_version_scip`.

5. **`symbol_references` (V7):**
   - **Columns:** `id (PK)`, `repository_version_id (FK -> repository_versions ON DELETE CASCADE)`, `source_file_id`, `source_symbol_id`, `target_symbol_id`, `reference_key VARCHAR(64)`, `reference_kind IN ('IMPORT','EXTENDS','IMPLEMENTS','TYPE_REF','ANNOTATION','THROWS','CALL','CONSTRUCTOR_CALL','FIELD_ACCESS','METHOD_REF')`, `candidate_target_name`, `qualifier`, `arity`, `resolution_status IN ('RESOLVED','UNRESOLVED','AMBIGUOUS','EXTERNAL','UNSUPPORTED')`, `resolution_method IN ('FULLY_QUALIFIED_NAME','ENCLOSING_TYPE','EXPLICIT_IMPORT','SAME_PACKAGE','WILDCARD_IMPORT','JAVA_LANG','STATIC_IMPORT','MEMBER_LOOKUP','INHERITANCE_LOOKUP','CONSTRUCTOR_LOOKUP','RECEIVER_FIELD_TYPE_LOOKUP','EXTERNAL_NAMESPACE','EXTERNAL_IMPORT','NONE')`, `candidate_target_symbol_keys (TEXT[])`, `external_fqn`, `diagnostic_code`, `start_byte`, `end_byte`, `start_line`, `end_line`, `start_column`, `end_column`, `attribution_status IN ('ATTRIBUTED','FILE_LEVEL','UNATTRIBUTED_INITIALIZER','UNATTRIBUTED_SYNTAX_ERROR','UNATTRIBUTED_OTHER')`, `provenance`, `created_at`, `updated_at`.
   - **Constraints/Indexes:** `uq_symbol_references_version_key (repository_version_id, reference_key)`, composite FKs `fk_symbol_references_source_file_version (source_file_id, repository_version_id)` (`CASCADE`), `fk_symbol_references_source_symbol_version` (`SET NULL (source_symbol_id)`), `fk_symbol_references_target_symbol_version` (`SET NULL (target_symbol_id)`), plus composite indexes on `(repository_version_id, source_file_id)`, `(repository_version_id, source_symbol_id)`, `(repository_version_id, target_symbol_id)`, `(repository_version_id, resolution_status)`, `(repository_version_id, reference_kind)`.

6. **`dependency_edges` (V2):**
   - **Columns:** `id (PK)`, `repository_version_id (FK -> repository_versions ON DELETE CASCADE)`, `source_symbol_id`, `target_symbol_id`, `edge_type IN ('CALLS','EXTENDS','IMPLEMENTS','IMPORTS','TESTS','DEPENDS_ON')`, `provenance`, `confidence (0..1]`, `weight (0..1]`, `created_at`.
   - **Constraints/Indexes:** `chk_dependency_edges_no_self_loop (source_symbol_id <> target_symbol_id)`, `uq_dependency_edges_unique (repository_version_id, source_symbol_id, target_symbol_id, edge_type)`, composite FKs on `(source_symbol_id, repository_version_id)` and `(target_symbol_id, repository_version_id)` (`ON DELETE CASCADE`), `idx_dependency_edges_reverse` (covering `source_symbol_id, weight, confidence`), `idx_dependency_edges_forward`.

7. **`analysis_jobs` (V4):**
   - **Columns:** `id (PK)`, `repository_id (FK -> repositories ON DELETE CASCADE)`, `pull_request_revision_id`, `repository_version_id`, `webhook_delivery_id`, `job_type IN ('INDEX_REPOSITORY','ANALYZE_PR')`, `target_sha`, `idempotency_key`, `status IN ('PENDING','RUNNING','COMPLETED','FAILED','CANCELLED')`, `worker_id`, `heartbeat_at`, `lease_expires_at`, `next_attempt_at`, `attempt_count`, `max_attempts`, `error_message`, `enqueued_at`, `started_at`, `completed_at`, `created_at`.
   - **Constraints/Indexes:** Composite FK `fk_analysis_jobs_repo_version (repository_version_id, repository_id)` (`ON DELETE SET NULL`), partial unique active idempotency index, pending/expired/sweeper indexes.

**Schema Assessment:** Every table required for Phase 3A Explorer is already normalized, indexed, and protected by database-enforced composite `(id, repository_version_id)` and `(id, repository_id)` foreign keys. **No Flyway migrations are needed for Phase 3A.**

---

## 3. Live Reference-Resolution Audit (P0.3 Indexed Private Repository)

Inspected the persisted snapshot from P0.3 manual acceptance (`RehanIslam09/SST-Java---Assignment`, `repository_id = 405f3790-af8f-493c-864d-56b6de83d734`, `repository_version_id = 7fe5d859-7d35-4b02-ac1a-4850f2e981bd`, `commit_sha = 53d8293d2b0beba48cae6df252619ed3dae685c4`).

### Observed Inventory & Symbol Breakdown
- **4 Java Files (`is_test = false`):** `Main.java` (383 lines), `SST_2D_Arrays.java` (34 lines), `TwoD_Arrays_Chapter1_4.java` (362 lines), `TwoD_Arrays_Chapter5_N.java` (190 lines).
- **13 Symbols (`resolution_source = TREE_SITTER`, `extraction_status = PARSED`):**
  - `Main.java` (`7` symbols): `Main` (`CLASS`), `Main#main`, `Main#solve` (line 196, `String solve(String)`), `Main#solve2` (line 226), `Main#solve` (line 236, `int[] solve(int[],int,int)`), `Main#incrementArray` (line 294), `Main#solve` (line 334, `int solve(int[],int)`).
  - `SST_2D_Arrays.java` (`2`): `SST_2D_Arrays` (`CLASS`), `SST_2D_Arrays#main`.
  - `TwoD_Arrays_Chapter1_4.java` (`2`): `TwoD_Arrays_Chapter1_4` (`CLASS`), `TwoD_Arrays_Chapter1_4#main`.
  - `TwoD_Arrays_Chapter5_N.java` (`2`): `TwoD_Arrays_Chapter5_N` (`CLASS`), `TwoD_Arrays_Chapter5_N#main`.

### Observed Reference Distribution (`212` Total Rows)

| Status | Count | % | Resolution Method(s) | Reference Kinds |
|---|---:|---:|---|---|
| `RESOLVED` | `4` | `1.9%` | `MEMBER_LOOKUP` (`4`) | `CALL` (`4`) |
| `EXTERNAL` | `75` | `35.4%` | `JAVA_LANG` (`66`), `EXTERNAL_IMPORT` (`9`) | `FIELD_ACCESS` (`55`), `TYPE_REF` (`12`), `IMPORT` (`3`), `CONSTRUCTOR_CALL` (`3`), `CALL` (`2`) |
| `UNRESOLVED` | `133` | `62.7%` | `NONE` (`133`, `diagnostic_code = UNKNOWN_RECEIVER_TYPE`) | `CALL` (`76`), `FIELD_ACCESS` (`57`) |
| `AMBIGUOUS` | `0` | `0.0%` | — | — |
| `UNSUPPORTED` | `0` | `0.0%` | — | — |

- **Attribution & Provenance:** `209` `ATTRIBUTED`, `3` `FILE_LEVEL` (the `3` `import java.util.Scanner` directives); all `212` have `provenance = TREE_SITTER`.
- **Integrity Checks:** `0` duplicate `reference_key` rows, `0` cross-version symbol mismatches, `0` cross-version edge mismatches, and `0` orphan edges lacking `RESOLVED` `symbol_references` evidence.

### Why `212` References Produced Exactly `4` Dependency Edges
Inspecting `WorkerReferencePersistenceRepository.replaceVersionReferencesAndEdges(...)` explains the exact mapping:
1. `dependency_edges` stores **only internal symbol-to-symbol relationships** where `status == RESOLVED`, `sourceSymbolId != null`, `targetSymbolId != null`, `sourceSymbolId != targetSymbolId`, and `mapEdgeType(kind) != null` (deduplicated by `(source_symbol_id, target_symbol_id, edge_type)`).
2. **`75` `EXTERNAL` references** target JDK types/fields (`System.out` 52x, `String` 9x, `Scanner` 9x, `System.in` 3x, `Character.isLowerCase`/`isUpperCase` 2x). They have `target_symbol_id = NULL` (`external_fqn` populated) and correctly do not emit internal `dependency_edges`.
3. **`133` `UNRESOLVED` references (`UNKNOWN_RECEIVER_TYPE`)** fall into three expected Phase 2E.2 gaps:
   - Chained calls on `System.out` (`System.out.println` / `print`: `52` calls): `System.out` resolves to `EXTERNAL` (`java.lang.System#out`), and the resolver does not model external `PrintStream` return/field members.
   - Local variable method calls (`scanner.nextInt/nextLine/close`: `20`, `str.length/charAt`: `2`, `A.substring/length`: `2`): Phase 2E.2 tracks enclosing class fields (`RECEIVER_FIELD_TYPE_LOOKUP`), not method-local variable declarations (`Scanner scanner`, `String str`).
   - Java built-in array `.length` field accesses (`matrix.length`, `matrix[i].length`, `A.length`, etc.: `57`): `length` on arrays is not a declared repository field symbol.
4. **The remaining `4` internal calls** in `Main.java` (`Main#main` calling `solve(1)` at line 53, `solve2(2)` at line 147, `solve(3)` at line 154, and `incrementArray(1)` at line 164) resolved cleanly via `MEMBER_LOOKUP` to distinct `target_symbol_id` UUIDs (including two distinct overloaded `Main#solve` symbols `f33cf7cc...` and `3d2bbba4...`), generating all **`4` `CALLS` edges** (`confidence = 0.85`, `provenance = TREE_SITTER`).
5. **Conclusion:** `212 -> 4` is **expected deterministic behavior** for these 4 standalone single-file classroom exercises (`SST_2D_Arrays`, `TwoD_Arrays_Chapter1_4`, `TwoD_Arrays_Chapter5_N` have only a `main` method calling JDK/arrays; only `Main.java` defines internal helper methods). **UX Implication for Phase 3A:** Because overloaded `Main#solve` methods share `qualified_name = 'Main#solve'`, Phase 3A symbol/edge DTOs must expose `canonicalSignature` (and `symbolKey`/`startLine`) so the UI clearly distinguishes overloaded nodes, and must surface `resolutionStatus`, `resolutionMethod`, `externalFqn`, and `diagnosticCode` so `UNRESOLVED` / `EXTERNAL` references are transparent rather than appearing broken.

---

## 4. Existing Backend API Capabilities

| Controller / Route | Handler | Current Behavior | Security (`SecurityConfig`) |
|---|---|---|---|
| `GET /api/v1/repositories` | `RepositoryReadController.listRepositories(page, size, q)` | Paged `RepositorySummaryDto` aggregated strictly from latest `repository_versions` row (`PENDING_DELETE` excluded) | `GET /api/v1/**` permitted when `quill.api.public-read-enabled=true` |
| `GET /api/v1/pull-requests` | `PullRequestReadController.listPullRequests(page, size)` | Paged `PullRequestSummaryDto` | Permitted when `public-read-enabled=true` |
| `GET /api/v1/pull-requests/{id}` | `PullRequestReadController.getPullRequest(id)` | `PullRequestDetailDto` (summary, latest revision, job, snapshot counts, findings) | Permitted when `public-read-enabled=true` |
| `GET /api/v1/github/status`, `/install-url`, `/callback`, `/installations/{id}/repositories`, `POST .../select` | `GitHubIntegrationController` | Onboarding, repository selection, `INDEX_REPOSITORY` job creation | `GET /api/v1/**` and `POST .../select` permitted when `public-read-enabled=true` |
| `POST /api/webhooks/github` | `GitHubWebhookController` | HMAC-SHA256 verified PR event ingestion | `permitAll()` (HMAC enforced) |

*(Note: Live DB also contains `RehanIslam09/VR-World-Website` (`81aca5a9-...`) with an earlier pre-P0.2 `FAILED` `INDEX_REPOSITORY` job and `PENDING` version; Phase 3A should also consider surfacing job status/errors clearly on repository detail.)*

---

## 5. Proposed Backend Read API Contracts (Phase 3A.1)

All new read endpoints live under `RepositoryExplorerController` (`/api/v1/repositories/{repositoryId}/...`) backed by read-only `RepositoryExplorerJdbcRepository` (`@Transactional(readOnly = true)`), returning dedicated immutable Java `record` DTOs (never JPA entities or local filesystem paths).

### 5.1 Isolation & Version Resolution Contract
- **Repository Check:** Every query joins/checks `repositories r WHERE r.id = :repositoryId AND r.status <> 'PENDING_DELETE'` (else `404 ResourceNotFoundException`).
- **Version Resolution:** If `?versionId=<uuid>` is provided, verify it belongs to `repositoryId` (`WHERE rv.id = :versionId AND rv.repository_id = :repositoryId`, else `404`); if omitted, resolve the repository's latest `repository_versions` row (`ORDER BY created_at DESC, id DESC LIMIT 1`).
- **Pagination:** Enforce `page >= 0` and `1 <= size <= 100` (consistent with `RepositoryReadJdbcRepository.MAX_PAGE_SIZE`); note `GlobalExceptionHandler` maps `IllegalArgumentException` / `InvalidDataAccessApiUsageException` cleanly if validated in controller (`400`) vs repository. Validating `UUID` path/query parameters and paging bounds in controller ensures clean `400 Bad Request` responses consistently.

### 5.2 Endpoint Specifications

1. **`GET /api/v1/repositories/{repositoryId}` — Repository Detail & Versions**
   - **Response (`RepositoryDetailDto`):**
     - `repository`: `RepositorySummaryDto` (latest-version stats)
     - `versions`: `List<RepositoryVersionDto>` (`id`, `commitSha`, `indexStatus`, `indexedAt`, `createdAt`, `fileCount`, `symbolCount`, `referenceCount`, `edgeCount`)
     - `recentJobs`: `List<RepositoryAnalysisJobDto>` (`id`, `repositoryVersionId`, `jobType`, `targetSha`, `status`, `attemptCount`, `maxAttempts`, `errorMessage`, `startedAt`, `completedAt`, `createdAt`) — capped to recent jobs (e.g. latest `20`)

2. **`GET /api/v1/repositories/{repositoryId}/versions/{versionId}/files` — Discovered Files**
   - **Query Params:** `page` (0), `size` (50, max 100), `q` (path search), `language` (e.g. `JAVA`), `isTest` (`Boolean`).
   - **Response:** `PagedResponse<RepositoryFileDto>` (`id`, `repositoryVersionId`, `filePath`, `previousPath`, `language`, `contentHash`, `lineCount`, `isTest`, `symbolCount`, `referenceCount`, `createdAt`).

3. **`GET /api/v1/repositories/{repositoryId}/versions/{versionId}/files/{fileId}` — File Detail**
   - Validates `(fileId, versionId)` + `(versionId, repositoryId)`.
   - **Response (`RepositoryFileDetailDto`):** `file` (`RepositoryFileDto`), `symbols` (`List<SymbolSummaryDto>` ordered by `startLine ASC`), `outgoingReferencesCount` by `resolutionStatus`.

4. **`GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols` — Symbol Search & Listing**
   - **Query Params:** `page` (0), `size` (50, max 100), `fileId` (`UUID`), `kind` (enum filter), `q` (`qualified_name` / `simple_name` / `canonical_signature` ILIKE).
   - **Response:** `PagedResponse<SymbolSummaryDto>` (`id`, `fileId`, `filePath`, `parentSymbolId`, `symbolKey`, `qualifiedName`, `simpleName`, `canonicalSignature`, `kind`, `visibility`, `returnType`, `extractionStatus`, `startLine`, `endLine`, `isTest`, `incomingEdgeCount`, `outgoingEdgeCount`).

5. **`GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}` — Symbol Detail**
   - Validates `(symbolId, versionId)` + `(versionId, repositoryId)`.
   - **Response (`SymbolDetailDto`):** Full `symbols` metadata (`modifiers`, `annotations`, `typeParameters`, `extendsTypes`, `implementsTypes`, `throwsTypes`, `resolutionSource`, `scipSymbol`, spans), `filePath`, `incomingEdges` (`List<DependencyEdgeWithEvidenceDto>`), `outgoingEdges` (`List<DependencyEdgeWithEvidenceDto>`), `outgoingReferences` (`List<SymbolReferenceDto>`), `incomingReferences` (`List<SymbolReferenceDto>`).

6. **`GET /api/v1/repositories/{repositoryId}/versions/{versionId}/references` — Reference Ledger & Filtering**
   - **Query Params:** `page` (0), `size` (50, max 100), `status` (`RESOLVED|UNRESOLVED|AMBIGUOUS|EXTERNAL|UNSUPPORTED`), `kind`, `sourceFileId`, `sourceSymbolId`, `targetSymbolId`, `q` (`candidate_target_name` / `qualifier` / `external_fqn`).
   - **Response:** `PagedResponse<SymbolReferenceDto>` (`id`, `referenceKey`, `referenceKind`, `resolutionStatus`, `resolutionMethod`, `attributionStatus`, `provenance`, `sourceFileId`, `sourceFilePath`, `sourceSymbolId`, `sourceSymbolName`, `sourceCanonicalSignature`, `targetSymbolId`, `targetSymbolName`, `targetCanonicalSignature`, `targetFilePath`, `qualifier`, `candidateTargetName`, `arity`, `externalFqn`, `diagnosticCode`, `candidateTargetSymbolKeys`, `startLine`, `endLine`, `startColumn`, `endColumn`).

7. **`GET /api/v1/repositories/{repositoryId}/versions/{versionId}/graph` — Version-Scoped Dependency Graph & Supporting Evidence**
   - **Query Params:** `focusSymbolId` (`UUID`, optional — defaults to full bounded graph when total symbols <= limit, or neighborhood up to `depth`), `depth` (`1..3`, default `1`), `maxNodes` (`1..200`, default `100`), `edgeType` (optional filter).
   - **Response (`RepositoryDependencyGraphDto`):**
     - `repositoryVersionId`, `commitSha`, `truncated` (`boolean`), `totalVersionSymbols`, `totalVersionEdges`
     - `nodes`: `List<GraphSymbolNodeDto>` (`symbolId`, `fileId`, `filePath`, `qualifiedName`, `simpleName`, `canonicalSignature`, `kind`, `startLine`, `endLine`, `hopDistance`, `isFocus`)
     - `edges`: `List<GraphDependencyEdgeDto>` (`id`, `sourceSymbolId`, `targetSymbolId`, `edgeType`, `provenance`, `confidence`, `weight`, `evidence`: `List<EdgeReferenceEvidenceDto>` joined from `symbol_references` matching `(repository_version_id, source_symbol_id, target_symbol_id)` with `resolution_status = 'RESOLVED'`, exposing `referenceId`, `referenceKind`, `resolutionMethod`, `sourceFilePath`, `startLine`, `endLine`, `startColumn`, `endColumn`, `candidateTargetName`)

---

## 6. Frontend Readiness & Required Changes

### Current State (`apps/frontend`)
- **Framework & Dependencies:** Next.js `16.5.1`, React `19.3.1`, TypeScript `5.9.3`, Tailwind CSS v4, `@xyflow/react` `^13.1.0`, `zod` `^4.3.6`, `lucide-react`. Frontend verification passed (`tsc --noEmit`: 0 errors; `vitest run`: `13/13` tests passing across `quill-repository-integration.test.tsx` and `quill-ui.test.tsx`).
- **API Client (`src/lib/api/quillClient.ts`), Schemas (`src/lib/schemas/quill.ts`), Types (`src/types/quill.ts`):**
  - Clean separation via `QuillApiClient` interface (`HttpQuillApiClient` with Zod validation, timeouts, `QuillApiError` taxonomy vs `MockQuillApiClient` only when `NEXT_PUBLIC_QUILL_DEMO_MODE=true`).
  - Currently supports `listRepositoriesPage`, `listPullRequestsPage`, `getPullRequestDetailLive`, and GitHub onboarding endpoints — **zero methods or Zod schemas** for repository detail, versions, files, symbols, references, or dependency graph.
- **Routes & Pages:**
  - `/app` (`src/app/app/page.tsx`) & `/app/repositories` (`src/app/app/repositories/page.tsx`) consume real `RepositorySummary`, render index statuses (`READY`, `INDEXING`, `PARTIAL`, `FAILED`, `PENDING`), and render a reference resolution bar (`resolved`, `external`, `ambiguous`, `unresolved`).
  - `/app/repositories` rows are **non-clickable** — there is no `/app/repositories/[id]` Explorer route yet.
- **Graph Component (`src/components/graph/BlastRadiusGraph.tsx`):**
  - Uses `@xyflow/react` with dark Apple-minimal glass styling (`#0A0A0C`, `#0A84FF`, `#30D158`, `#FFD60A`, `#FF453A`), currently coupled to `DependencyNode` (`role: CHANGED|IMPACTED|BREAKING|TEST`, hardcoded `DEFAULT_POSITIONS` for PR mock IDs).
  - Needs a clean repository-graph adapter or dedicated `RepositoryDependencyGraph` component rendering real `GraphSymbolNodeDto` / `GraphDependencyEdgeDto` with deterministic auto-layout (DAG/layered or grid by file/hop) and displaying `canonicalSignature` + `filePath:startLine` without fabricated PR `BREAKING`/`CHANGED` roles!

### Required Frontend Changes (Phase 3A.2)
1. **Extend Types, Zod Schemas, & `QuillApiClient`:**
   - Add DTO types and strict Zod schemas in `src/types/quill.ts` and `src/lib/schemas/quill.ts` for `RepositoryDetail`, `RepositoryFile`, `RepositoryFileDetail`, `SymbolSummary`, `SymbolDetail`, `SymbolReference`, and `RepositoryDependencyGraph`.
   - Implement endpoints on `HttpQuillApiClient` (and empty/unavailable or clean demo fixtures ONLY in `MockQuillApiClient`, never falling back silently in live mode).
2. **Add `/app/repositories/[id]` Explorer Route + Link From `/app` & `/app/repositories`:**
   - Preserve `AppShell`, `#000000` / `#0A0A0C` surfaces, `#F5F5F7` / `#A1A1A6` / `#6E6E73` text hierarchy, `#0A84FF` single accent, and semantic status colors.
   - **Header & Version Selector:** Repository metadata, branch, snapshot selector (`repository_versions` dropdown switching `?versionId=`), index status badge, and recent `analysis_jobs` execution history (including surfaced `error_message` on failed jobs).
   - **Tabbed / Split Explorer Views:**
     - **Files & Symbols:** Filterable file list -> clicking a file loads its symbols (showing `canonicalSignature`, `kind`, `startLine..endLine`).
     - **References:** Filterable reference ledger by status (`RESOLVED`, `EXTERNAL`, `UNRESOLVED`, `AMBIGUOUS`), kind (`CALL`, `FIELD_ACCESS`, `IMPORT`, `TYPE_REF`, `EXTENDS`, `IMPLEMENTS`, etc.), showing exact source file, `startLine:startColumn`, `resolutionMethod`, `externalFqn` / `diagnosticCode`.
     - **Dependency Graph + Evidence Inspector:** Interactive `@xyflow/react` graph backed by real `dependency_edges` (`CALLS`, `EXTENDS`, `IMPLEMENTS`, `DEPENDS_ON`), plus an evidence inspector drawer showing the exact `symbol_references` rows (`filePath`, `startLine:startColumn`, `resolutionMethod`, `provenance`) proving each selected edge or node.
   - **Honest Loading, Empty, Partial, & Error States:** Skeleton loaders, clear empty states for non-Java / 0-edge / unindexed versions, retry buttons on `QuillApiError`, and non-intrusive notice explaining `EXTERNAL` vs `UNRESOLVED` (`UNKNOWN_RECEIVER_TYPE`) scopes.

---

## 7. Security & Repository-Version Isolation Considerations

1. **Strict Repository & Version Scoping:** Every backend explorer query must filter explicitly on BOTH `repository_id` and `repository_version_id` (mirroring DB composite FKs) and reject `repositories.status = 'PENDING_DELETE'` with `404`. Never query `files`, `symbols`, `symbol_references`, or `dependency_edges` by child `id` alone without asserting parent `(repository_version_id, repository_id)` ownership.
2. **DTO-Only Projection:** Never serialize JPA entities, workspace filesystem paths (`WORKSPACE_SANDBOX_ROOT`), `.git` URLs, or GitHub installation secrets/tokens.
3. **Bounded Queries & Input Validation:** Enforce `UUID` format validation on path/query IDs (`400 Bad Request`), `1 <= size <= 100` pagination caps, and `maxNodes <= 200` / `depth <= 3` bounds on graph queries to prevent unbounded graph expansion or memory exhaustion.
4. **Access Control Boundary (`SecurityConfig`):** Read endpoints inherit `SecurityConfig`'s `GET /api/v1/**` rule (`quill.api.public-read-enabled=true` in local dev, `denyAll()` by default when disabled), keeping the surface ready for user auth/RBAC filtering via `repository_connections` in a later phase.

---

## 8. Proposed Implementation Milestones

### Milestone 3A.1 — Backend Repository Explorer Read APIs & Queries
- Implement `RepositoryExplorerDto` records (`RepositoryDetailDto`, `RepositoryVersionDto`, `RepositoryAnalysisJobDto`, `RepositoryFileDto`, `RepositoryFileDetailDto`, `SymbolSummaryDto`, `SymbolDetailDto`, `SymbolReferenceDto`, `RepositoryDependencyGraphDto`).
- Implement `RepositoryExplorerJdbcRepository` with parameterized, composite-scoped PostgreSQL queries (including bounded BFS/CTE neighborhood traversal for `focusSymbolId` and `symbol_references` evidence joins).
- Implement `RepositoryExplorerController` under `/api/v1/repositories/{repositoryId}/...` with strict `UUID`/bounds validation.
- **Verification:** Controller MockMvc tests (`*Test.java`) + Testcontainers PostgreSQL 17 integration tests (`*IT.java`) testing multi-version isolation, cross-repo isolation, overloaded symbols (`Main#solve`), edge-to-reference evidence mapping, pagination, and `400`/`404` handling + Checkstyle `0` violations + full `.\mvnw.cmd clean verify -T 1C`.

### Milestone 3A.2 — Frontend Repository Explorer UI & Live Integration
- Extend `src/types/quill.ts`, `src/lib/schemas/quill.ts`, and `src/lib/api/quillClient.ts` (`HttpQuillApiClient` + `MockQuillApiClient`).
- Link repository rows in `/app` and `/app/repositories` to `/app/repositories/[id]`.
- Build `/app/repositories/[id]` with snapshot switcher, jobs status panel, Files + Symbols browser, Reference Ledger with resolution filters & line/column evidence, and `@xyflow/react` `RepositoryDependencyGraph` + Edge/Node Evidence Drawer.
- **Verification:** Vitest integration tests covering live schema validation, version switching, overload signature display, edge evidence inspection, loading/empty/error/404 states, plus `npm run typecheck`, `npm run lint`, `npm run build`.

### Milestone 3A.3 — End-to-End Acceptance Against Real Indexed Private Repository
- Run live stack (`PostgreSQL 17`, `Redis 7`, `apps/backend`, `apps/workers`, `apps/frontend`) against `RehanIslam09/SST-Java---Assignment` (`4` files, `13` symbols, `212` references, `4` edges).
- Verify HTTP API responses match PostgreSQL records exactly (`0` fabricated nodes/edges, all `3` `Main#solve` overloads cleanly disambiguated) and inspect `/app/repositories/405f3790-af8f-493c-864d-56b6de83d734` end-to-end in live browser verification.

---

## 9. Acceptance Criteria Summary

- All `GET /api/v1/repositories/{repositoryId}/...` endpoints return strictly version-isolated real PostgreSQL data with `0` cross-repository or cross-version leakage.
- Every dependency edge displayed in API and UI includes traceable `symbol_references` evidence (`sourceFilePath`, `startLine`, `endLine`, `startColumn`, `endColumn`, `resolutionMethod`, `provenance`).
- Overloaded methods (`Main#solve(String)`, `Main#solve(int[],int,int)`, `Main#solve(int[],int)`) are unambiguously rendered via `canonicalSignature` and `symbolId`.
- Live frontend mode makes zero mock fallback calls when backend requests fail (`QuillApiError` rendered cleanly with Retry).
- Full Maven `clean verify -T 1C` (`0` Checkstyle violations) and frontend `typecheck`, `lint`, `test`, `build` pass after implementation.

---

## 10. Risks & Dependencies

1. **Pre-P0.2 Historical Data in Local Dev DB:** `RehanIslam09/VR-World-Website` (`81aca5a9-...`) still holds a `PENDING` version and historical `FAILED` job (`Unsupported jobType in Phase 1E: INDEX_REPOSITORY`). **Mitigation:** Ensure `RepositoryDetailDto.recentJobs` surfaces `error_message` cleanly and the UI renders an honest `PENDING`/`FAILED` state (with 0 files/symbols) rather than assuming every repository is `READY`. *(Optional re-trigger can be offered cleanly in a later UX pass, out of scope for read-only 3A.1 unless explicitly requested.)*
2. **High `UNRESOLVED` Rate on Local-Variable / JDK-Chained Calls (`133 / 212` in sample repo):** Users seeing `62.7% UNRESOLVED` might assume an indexing failure if unexplained. **Mitigation:** Display `diagnosticCode` (`UNKNOWN_RECEIVER_TYPE`), `resolutionMethod`, and concise explanatory copy clarifying that Tree-sitter static resolution intentionally marks unknown local/array/chained receivers `UNRESOLVED` rather than guessing false edges.
3. **Graph Layout & Payload Size on Larger Repositories:** Whole-repository graphs with thousands of symbols can overwhelm `@xyflow/react` and browser layout. **Mitigation:** Default `maxNodes=100`, `depth=1..3` centered on a selected `focusSymbolId`, return `truncated=true` metadata, and show clear truncation/focus controls in the UI.
4. **Java Overloads Sharing `qualified_name`:** As observed in `Main.java`, `Main#solve` occurs 3 times with identical `qualified_name`. **Mitigation:** Always key React nodes/rows by `symbolId` (UUID) and display `canonicalSignature` alongside `startLine`.
5. **Security / Auth Dependency:** `quill.api.public-read-enabled=true` is used for local development; before multi-tenant production exposure, Spring Security must enforce authenticated `user_id` ownership against `repository_connections`.
