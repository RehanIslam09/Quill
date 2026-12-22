# Phase 3A.1 — Repository Explorer Backend Read APIs

**Status:** Implemented & verified (`BUILD SUCCESS`, 7/7 Maven modules, 0 Checkstyle violations)  
**Scope:** Read-only, version-isolated REST endpoints under `/api/v1/repositories` exposing persisted PostgreSQL repository intelligence from V1–V7 (`repositories`, `repository_versions`, `analysis_jobs`, `files`, `symbols`, `symbol_references`, `dependency_edges`).

---

## 1. Architecture & Components

All code resides in `apps/backend` following the existing layered architecture:

| Component | Path | Responsibility |
|---|---|---|
| Controller | `apps/backend/src/main/java/dev/quill/backend/api/RepositoryExplorerController.java` | REST endpoint bindings, default pagination/filter parameters |
| Service | `apps/backend/src/main/java/dev/quill/backend/api/RepositoryExplorerService.java` | UUID validation, pagination/limit bounds, enum/category normalization, SQL `LIKE` escaping |
| JDBC Repository | `apps/backend/src/main/java/dev/quill/backend/persistence/jdbc/RepositoryExplorerJdbcRepository.java` | Version-isolated parameterized SQL queries, batch evidence span loading |
| DTOs | `apps/backend/src/main/java/dev/quill/backend/api/dto/*` | Immutable Java records with defensive collection copies |

Validating UUIDs, paging bounds, and filter enums in `RepositoryExplorerService` ensures invalid arguments throw `IllegalArgumentException` directly into `GlobalExceptionHandler` (`400 Bad Request`), rather than being wrapped in `InvalidDataAccessApiUsageException` by Spring's `@Repository` exception translation.

---

## 2. Implemented Endpoints

All endpoints use `@RequestMapping("/api/v1/repositories")` alongside the existing `GET /api/v1/repositories` list endpoint in `RepositoryReadController`.

| # | Method & Path | Query Params & Defaults | Response DTO |
|---|---|---|---|
| A | `GET /api/v1/repositories/{repositoryId}` | — | `RepositoryDetailDto` |
| B | `GET /api/v1/repositories/{repositoryId}/versions` | `page=0`, `size=20` (max `100`) | `PagedResponse<RepositoryVersionDto>` |
| C | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/files` | `page=0`, `size=50` (max `100`), `language`, `category`, `isTest`, `pathPrefix` | `PagedResponse<RepositoryFileDto>` |
| D | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/files/{fileId}` | — | `RepositoryFileDetailDto` |
| E | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols` | `page=0`, `size=50` (max `100`), `fileId`, `kind`, `q` | `PagedResponse<SymbolSummaryDto>` |
| F | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}` | — | `SymbolDetailDto` |
| G | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}/references/summary` | — | `SymbolReferenceSummaryDto` |
| H | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}/references` | `page=0`, `size=50` (max `100`), `direction=ALL`, `status`, `kind` | `PagedResponse<SymbolReferenceDto>` |
| I | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}/dependencies` | `direction=ALL`, `edgeType`, `limit=100` (max `200`) | `SymbolDependenciesDto` |

---

## 3. Response Schemas & Nullability

### `RepositoryDetailDto`
- `id`, `owner`, `name`, `fullName`, `isPrivate`, `repositoryStatus`: persisted `repositories` fields (nullable fields: `defaultBranch`, `primaryLanguage`).
- `latestVersionId`, `latestCommitSha`, `latestIndexStatus`, `lastIndexedAt`: nullable when the repository has not yet created/indexed a `repository_versions` row (`created_at DESC, id DESC LIMIT 1`).
- Aggregate counts for the latest version (`0` when no version exists): `fileCount`, `javaFileCount`, `symbolCount`, `referenceCount`, `resolvedReferenceCount`, `unresolvedReferenceCount`, `ambiguousReferenceCount`, `externalReferenceCount`, `unsupportedReferenceCount`, `edgeCount`.

### `RepositoryVersionDto`
- `id`, `repositoryId`, `commitSha`, `indexStatus`, `createdAt`, `indexedAt` (nullable until indexed).
- Snapshot counts: `fileCount`, `javaFileCount`, `symbolCount`, `referenceCount`, `edgeCount`.
- `latestJob` (`VersionAnalysisJobInfo`, nullable if no `analysis_jobs` row references that `repository_version_id`): `id`, `jobType`, `status`, `attemptCount`, `maxAttempts`, `errorMessage` (nullable), `startedAt` (nullable), `completedAt` (nullable), `createdAt`.

### `RepositoryFileDto` & `RepositoryFileDetailDto`
- `RepositoryFileDto`: `id`, `repositoryVersionId`, `filePath`, `previousPath` (nullable), `language`, `contentHash`, `lineCount`, `isTest`, `createdAt`, `symbolCount`, `referenceCount`.
- `RepositoryFileDetailDto`: `file`, `referenceStatusCounts` (`Map<String, Long>` keyed by `resolution_status`), `symbols` (`List<SymbolSummaryDto>` ordered by `start_line ASC, start_byte ASC NULLS LAST, id ASC`).

### `SymbolSummaryDto` & `SymbolDetailDto`
- Overloaded methods preserve distinct `id`, `symbolKey`, and `canonicalSignature`.
- `SourceSpanDto`: `startLine`, `endLine`, `startByte` (nullable), `endByte` (nullable), `startColumn` (nullable), `endColumn` (nullable).
- `SymbolDetailDto` includes complete V6 metadata: `parentSymbolId` / `parentSymbolKey` / `parentQualifiedName` (nullable for top-level symbols), `identityVersion`, `scipSymbol` (nullable), `signature` (nullable), `visibility` (nullable), `resolutionSource`, `returnType` (nullable), `modifiers`, `annotations`, `typeParameters`, `extendsTypes`, `implementsTypes`, `throwsTypes`, `isTest`, `extractionStatus`, `createdAt`.

### `SymbolReferenceSummaryDto` & `SymbolReferenceDto`
- `SymbolReferenceSummaryDto`: `repositoryVersionId`, `symbolId`, plus `outgoing` and `incoming` `DirectionReferenceCounts` (`total`, `byResolutionStatus`, `byReferenceKind`, `byResolutionMethod`).
- `SymbolReferenceDto`: preserves all five `resolutionStatus` values (`RESOLVED`, `UNRESOLVED`, `AMBIGUOUS`, `EXTERNAL`, `UNSUPPORTED`), plus `direction` (`OUTGOING`/`INCOMING`), `referenceKey`, `referenceKind`, `resolutionMethod`, `attributionStatus`, `provenance`, `sourceFileId`, `sourceFilePath`, `sourceSymbol` (`SymbolRefEndpointDto`, nullable if file-level/unattributed), `targetSymbol` (`SymbolRefEndpointDto`, nullable unless resolved), `qualifier` (nullable), `candidateTargetName`, `arity` (nullable), `candidateTargetSymbolKeys`, `externalFqn` (nullable), `diagnosticCode` (nullable), `span`, `createdAt`.

### `SymbolDependenciesDto`
- Direct 1-hop persisted `dependency_edges` only (`outgoing` and `incoming` lists capped at `limitPerDirection <= 200` with `outgoingTruncated` and `incomingTruncated` flags).
- Each `SymbolDependencyEdgeDto` carries `id`, `edgeType`, `provenance`, `confidence`, `weight`, `sourceSymbol`, `targetSymbol`, and batch-loaded `evidenceSpans` (`List<EdgeEvidenceSpanDto>`) joined from `symbol_references` (`resolution_status = 'RESOLVED'`).

---

## 4. Isolation, Index Usage & Safety

- **Composite Ownership Checks:** Every repository-level query excludes `status = 'PENDING_DELETE'`. Every version-scoped query verifies ownership `(repository_versions.id = ? AND repository_versions.repository_id = ? AND repositories.status <> 'PENDING_DELETE')` before querying child tables with `repository_version_id = ?`, failing closed with `404 ResourceNotFoundException` (`ProblemDetail`) when missing or out of scope so cross-repository / cross-version existence never leaks.
- **SQL Injection & Wildcard Escaping:** All SQL parameters use bound JDBC placeholders (`?`). Prefix (`pathPrefix`) and search (`q`) filters escape `\`, `%`, and `_` in `RepositoryExplorerService` and apply `ESCAPE '\'` in `ILIKE` predicates so filenames containing underscores (e.g. `SST_2D_Arrays.java`) match literally.
- **Zero N+1 Batch Evidence Loading:** `loadEdgeEvidenceSpans` loads supporting `symbol_references` rows across all returned dependency edges in one `WITH pairs AS (...)` + PostgreSQL array query (`unnest(?::uuid[], ?::uuid[])`).
- **Index Alignment:** Queries align with existing indexes `idx_files_version_is_test`, `idx_symbols_file_id`, `idx_symbols_file_span`, `idx_symbols_version_qualified`, `idx_symbols_version_simple`, `idx_symbol_references_version_source_file`, `idx_symbol_references_source_symbol`, `idx_symbol_references_target_symbol`, `idx_dependency_edges_forward`, and `idx_dependency_edges_reverse`.

---

## 5. Schema-Faithful Scope Limitations

- **File metadata (`files` V2 schema):** PostgreSQL `files` persists `line_count` and `is_test`, not `size_bytes`, `file_category`, `indexability_status`, or `exclusion_reason`. The explorer APIs expose persisted columns accurately without fabricating unstored fields. Parameter `category` (`TEST`/`TEST_CODE` vs `SOURCE`/`SOURCE_CODE`) maps deterministically onto `is_test`, and rejects conflicting `category` + `isTest` combinations with `400 Bad Request`.
- **Method parameters (`symbols` V6 schema):** Parameter types are persisted in `canonical_signature` and `signature` rather than a separate parameter array column, and are returned via those fields.
- **Security Posture:** Preserves `SecurityConfig` (`GET /api/v1/**` permitted only when `quill.api.public-read-enabled=true`; otherwise `denyAll()`).
- **Explicit Non-Goals:** No Flyway migrations, no new Maven dependencies, no frontend modifications, no speculative transitive graph traversal, no LLM/vector retrieval.

---

## 6. Verification Results

Executed `.\mvnw.cmd clean verify -T 1C` across all 7 Maven modules:
- **Checkstyle:** `0` violations across all 7 modules.
- **Unit Tests (Surefire — 106 passed, 0 failed, 0 errors, 0 skipped):**
  - `quill-code-indexer`: `49`
  - `quill-dependency-graph`: `8`
  - `quill-hybrid-retrieval`: `2`
  - `quill-review-engine`: `2`
  - `quill-backend`: `21` (including `6` in `RepositoryExplorerControllerTest`)
  - `quill-workers`: `24`
- **Integration Tests (Failsafe with PostgreSQL 17 Testcontainers — 44 passed, 0 failed, 0 errors, 0 skipped):**
  - `quill-backend`: `24` (including `4` in `RepositoryExplorerJdbcRepositoryIT`)
  - `quill-workers`: `20`
- **Build:** `BUILD SUCCESS` (`53.561 s` wall clock).
