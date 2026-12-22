# Phase 3A.1.1 — Repository Explorer API Acceptance Audit

**Date:** 2026-12-21  
**Scope:** Security, endpoint correctness, SQL/performance, and test-coverage acceptance audit of Phase 3A.1 (`apps/backend` read-only Repository Intelligence Explorer APIs).  
**Verification Baseline:** `.\mvnw.cmd clean verify -T 1C` — `BUILD SUCCESS` across `7/7` modules (`106` unit tests, `46` integration tests, `0` Checkstyle violations).

---

## 1. Security Findings

### 1.1 Current Authentication & Authorization Posture
Inspected `SecurityConfig.java`, `application.yml`, `application-local.yml`, `application-test.yml`, `RepositoryExplorerController.java`, `RepositoryReadController.java`, and `V1__init_extensions_and_auth.sql`:

| Question | Finding |
|---|---|
| Is user authentication required? | **No user authentication filter exists.** `SecurityConfig` sets stateless sessions and permits `/actuator/health`, `/actuator/health/**`, `/actuator/info`, and `POST /api/webhooks/github`. When `quill.api.public-read-enabled=false` (default), all `/api/v1/**` routes are denied (`denyAll()` -> `403`). When `quill.api.public-read-enabled=true`, all `GET /api/v1/**` endpoints (and `POST /api/v1/github/installations/*/repositories/select`) are permitted via `.permitAll()` with no caller identity. |
| Can private repository data be accessed unauthenticated? | **Yes, when `quill.api.public-read-enabled=true`.** Repositories with `is_private = true` are returned by both `GET /api/v1/repositories` and all 9 `/api/v1/repositories/{repositoryId}/...` endpoints, exposing repository names, file paths, symbol names, canonical signatures, dependency edges, and reference spans without authentication. |
| Are repository UUIDs treated as authorization? | **Partially in practice, and ineffective as an access control.** UUID v4 resource IDs are not sequential, **however** `GET /api/v1/repositories` enumerates every active repository's UUID (`id`, `fullName`, `owner`, `name`) directly when `public-read-enabled=true`. No endpoint checks `SecurityContextHolder` or `repository_connections`. |
| Are cross-repository and cross-version accesses rejected? | **Yes.** Every version-scoped query in `RepositoryExplorerJdbcRepository` runs `requireVersionInRepository(repositoryId, versionId)` (`rv.id = ? AND rv.repository_id = ? AND r.status <> 'PENDING_DELETE'`) and scopes child queries by `repository_version_id = ?`, failing closed with `404 ResourceNotFoundException` (`ProblemDetail`). |
| Are `PENDING_DELETE` repositories inaccessible? | **Yes.** Excluded in `getRepositoryDetail` (`r.status <> 'PENDING_DELETE'`), `requireActiveRepository`, `requireVersionInRepository`, and `RepositoryReadJdbcRepository.listRepositories`. |
| Does any endpoint expose sensitive secrets/credentials? | **No secrets exposed in explorer DTOs.** GitHub App private keys, JWTs, webhook secrets, installation tokens, `github_installations` credentials, and `users` emails are not queried or serialized (`installation_id` is omitted from `RepositoryDetailDto`). One operational caveat: `RepositoryVersionDto.VersionAnalysisJobInfo.errorMessage` exposes `analysis_jobs.error_message`, so worker exception messages must stay sanitized. |

### 1.2 Profile Isolation Finding (Fixed During Audit)
- `application.yml` sets `spring.profiles.active: ${SPRING_PROFILES_ACTIVE:local}` and imports optional `.env` files (`../../.env`), while `application-local.yml` hardcodes `quill.api.public-read-enabled: true` and `management.endpoint.health.show-details: always`.
- **Audit discovery:** Prior to this audit, `application-test.yml` did not override `quill.api.public-read-enabled: false`, so `@ActiveProfiles("test")` integration tests inherited `QUILL_API_PUBLIC_READ_ENABLED=true` from the local `.env` file (`QuillBackendContextIT` returned `404` from `RepositoryExplorerController` instead of `403` from `SecurityFilterChain`).
- **Fix applied:** Explicitly set `quill.api.public-read-enabled: false` in `apps/backend/src/test/resources/application-test.yml` and added HTTP `403 Forbidden` assertions in `QuillBackendContextIT`.

### 1.3 Required Production Security Controls (Before Multi-Tenant / External Deployment)
1. Implement user authentication (GitHub OAuth / signed session or JWT resource server) populating a verified `Principal` (`user_id`).
2. Enforce tenant/repository authorization against `repository_connections (user_id, repository_id, role)` before serving any `GET /api/v1/repositories/**` or `GET /api/v1/pull-requests/**` route.
3. Require non-local profiles (e.g., `prod`) with `quill.api.public-read-enabled=false` removed/disabled entirely for production builds so unauthenticated `.permitAll()` cannot be toggled via config.

---

## 2. Endpoint-by-Endpoint Correctness Findings

All 9 endpoints in `RepositoryExplorerController` -> `RepositoryExplorerService` -> `RepositoryExplorerJdbcRepository` were inspected against migrations V1–V7 and DTO records:

| # | Endpoint | Findings |
|---|---|---|
| A | `GET /api/v1/repositories/{repositoryId}` | Correctly excludes `PENDING_DELETE`, picks latest version (`created_at DESC, id DESC LIMIT 1`), falls back `last_indexed_at` via `COALESCE(lv.indexed_at, lr.last_ready_at)`, preserves `isPrivate`/`defaultBranch`/`primaryLanguage`, returns `0` counts and `null` version fields when no version exists, and `404` when missing. Matches `RepositoryReadJdbcRepository`. |
| B | `GET /api/v1/repositories/{repositoryId}/versions` | Enforces `requireActiveRepository`, stable tie-broken sort `created_at DESC, id DESC` preserved on outer query after left joins, nullable `indexedAt` and `latestJob` (`VersionAnalysisJobInfo`), accurate `fileCount`/`javaFileCount`/`symbolCount`/`referenceCount`/`edgeCount`. |
| C | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/files` | Enforces `requireVersionInRepository`, supports `language`, `category` (`TEST`/`TEST_CODE`/`SOURCE`/`SOURCE_CODE`), `isTest`, and `pathPrefix` (`LIKE` with escaped `\`, `%`, `_` via `ESCAPE '\'`), rejects conflicting `category` + `isTest` with `400`, stable tie-breaker `f.file_path ASC, f.id ASC`, exposes persisted V2 columns (`lineCount`, `isTest`) without inventing unpersisted fields (`sizeBytes`, `exclusionReason`). |
| D | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/files/{fileId}` | Enforces `requireVersionInRepository` + `f.id = ? AND f.repository_version_id = ?`, returns `404` for cross-version/missing `fileId`, accurate `referenceStatusCounts` grouped by `resolution_status`, symbols ordered deterministically by `s.start_line ASC, s.start_byte ASC NULLS LAST, s.id ASC`. |
| E | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols` | Enforces `requireVersionInRepository`, preserves overloaded methods as distinct entries via `id`, `symbolKey`, and `canonicalSignature`, supports `fileId`, `kind`, and escaped `ILIKE` search `q` across `qualified_name`, `simple_name`, and `canonical_signature`, deterministic tie-breaker `s.id ASC`, accurate nullable `startByte`/`endByte` and `null` columns on symbol `SourceSpanDto`. |
| F | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}` | Enforces `requireVersionInRepository` + `s.id = ? AND s.repository_version_id = ?`, exposes full V6 metadata (`identityVersion`, `modifiers`, `annotations`, `typeParameters`, `extendsTypes`, `implementsTypes`, `throwsTypes`, `returnType`, `extractionStatus`, nullable `parent*`/`scipSymbol`/`signature`). |
| G | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}/references/summary` | Enforces `requireSymbolInVersion` (fails closed `404` on out-of-scope symbol), aggregates `OUTGOING` (`source_symbol_id = ?`) and `INCOMING` (`target_symbol_id = ?`) separately grouped by `resolution_status`, `reference_kind`, and `resolution_method`, avoiding self-reference cross-contamination. |
| H | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}/references` | Enforces `requireSymbolInVersion`, preserves all 5 V7 statuses (`RESOLVED`, `UNRESOLVED`, `AMBIGUOUS`, `EXTERNAL`, `UNSUPPORTED`), handles nullable `sourceSymbol` (`FILE_LEVEL`/unattributed) and `targetSymbol` (non-resolved), preserves 6-field `SourceSpanDto` (`startLine`, `endLine`, `startByte`, `endByte`, `startColumn`, `endColumn`), deterministic sort `sf.file_path ASC, m.start_line ASC, m.start_column ASC, m.id ASC, m.direction ASC`. |
| I | `GET /api/v1/repositories/{repositoryId}/versions/{versionId}/symbols/{symbolId}/dependencies` | Enforces `requireSymbolEndpoint`, queries persisted 1-hop `dependency_edges` only (no speculative transitive traversal), preserves `edgeType`, `provenance`, `confidence`, `weight`, computes accurate `outgoingTruncated` / `incomingTruncated` flags using `limit + 1` fetch, batch-loads supporting `RESOLVED` `symbol_references` spans capped at `20` per `(source_symbol_id, target_symbol_id)` pair. |

---

## 3. SQL and Performance Findings

| Area | Assessment | Evidence & Notes |
|---|---|---|
| Join cardinality & duplicate rows | **Safe.** | `latest_jobs` in `listVersions` uses `DISTINCT ON (aj.repository_version_id)` so joining `pv.id` is at most 1:1. `sym_counts` / `ref_counts` in `listFiles` pre-aggregate by `file_id` / `source_file_id` on `paged_files` (`<= 100` rows) before joining. Symbol `LEFT JOIN` parents/files join on PK/composite FKs, yielding zero row multiplication. |
| Count queries & empty pages | **Accurate.** | `COUNT(*) OVER()` gives exact filtered totals in single-pass queries when rows exist; when `items.isEmpty() && offset > 0`, dedicated fallback `COUNT(*)` queries match the exact `WHERE` filters (same row cardinality as main queries). |
| N+1 query elimination | **Zero N+1.** | `loadEdgeEvidenceSpans` loads supporting spans across all returned outgoing + incoming edges in a single JDBC `PreparedStatement` using `ANY(?::uuid[])` arrays. |
| Index alignment | **Well-aligned for targeted filters; noted growth points.** | Queries align with V2/V6/V7 indexes (`idx_repository_versions_repo_status`, `idx_files_version_is_test`, `idx_symbols_file_id`, `idx_symbols_file_span`, `idx_symbol_references_version_source_file`, `idx_symbol_references_version_source_symbol`, `idx_symbol_references_version_target_symbol`, `idx_dependency_edges_forward`, `idx_dependency_edges_reverse`). |
| Large-repository / edge-case observations | **Documented, no migration justified yet.** | 1) `listSymbols` `ILIKE '%...%'` with `ORDER BY f.file_path` performs version-scoped table/index filter + sort; fast at current Java repo scale via `repository_version_id` isolation, would only warrant `pg_trgm` GIN indexes if repos grow to tens of thousands of symbols with frequent substring search. 2) `listSymbolReferences` sorts `matched` (bounded to refs touching 1 symbol) after joining `sf.file_path`. 3) `loadEdgeEvidenceSpans` predicates `source_symbol_id = ANY(?) AND target_symbol_id = ANY(?)` over the edge endpoint sets and matches `(src, dst)` pairs in Java; for dense graphs where an incoming source also directly references an outgoing target, joining `unnest(srcIds, dstIds)` would avoid fetching non-edge cross-pairs, though for 1-hop `limit <= 200` it is already single-query and accurate. 4) `MAX_EVIDENCE_SPANS_PER_EDGE = 20` caps evidence spans per edge without an explicit per-edge truncation indicator on `SymbolDependencyEdgeDto`. |

---

## 4. Test Coverage Matrix

Mapped all 9 endpoints to unit (`RepositoryExplorerControllerTest`), persistence/API IT (`RepositoryExplorerJdbcRepositoryIT`), and HTTP security IT (`QuillBackendContextIT`):

| Endpoint | Controller Unit Tests (`RepositoryExplorerControllerTest`) | Postgres IT (`RepositoryExplorerJdbcRepositoryIT`) | Security Filter IT (`QuillBackendContextIT`) |
|---|---|---|---|
| A. `GET /{repositoryId}` | `returnsRepositoryDetail`, invalid UUID `400`, `404` | `ACTIVE`/`isPrivate`/`PENDING_DELETE` `404`, missing `404`, zero-version repo | `403` when `public-read-enabled=false` |
| B. `GET /{repositoryId}/versions` | `listsVersionsWithDefaults`, paging `400` (`size=0`, `size=101`, `page=-1`, `page=MAX`, `page=abc`), `size=100` | Version ordering + `latestJob`, zero-version repo empty page, `PENDING_DELETE` `404`, out-of-range fallback count | `403` when `public-read-enabled=false` |
| C. `GET .../files` | `language`/`category`/`pathPrefix` normalization, invalid/conflicting `category`+`isTest` `400` | `JAVA` + `TEST` + escaped `SST_` prefix, empty version, cross-repo `404`, out-of-range fallback count | `403` when `public-read-enabled=false` |
| D. `GET .../files/{fileId}` | `listsFilesWithNormalizedFiltersAndReturnsFileDetail` | `referenceStatusCounts`, ordered `symbols`, cross-version `fileOld` `404` | Protected by `/api/v1/**` rule |
| E. `GET .../symbols` | `fileId`/`kind`/`q` filters & binding | Overload distinction (`solve(String)` vs `solve(int[],int,int)`), out-of-range fallback count | `403` when `public-read-enabled=false` |
| F. `GET .../symbols/{symbolId}` | `listsSymbolsAndReturnsSymbolDetail` | Full V6 arrays/spans/parent, cross-version `symOld` `404` | Protected by `/api/v1/**` rule |
| G. `GET .../references/summary` | `returnsReferenceSummaryListAndDependencies` | Outgoing/incoming breakdown across all 5 V7 statuses, zero-ref symbol `0` totals, cross-version `404` | Protected by `/api/v1/**` rule |
| H. `GET .../references` | `direction`/`status`/`kind` normalization, invalid `direction` `400` | `RESOLVED`, `UNRESOLVED`, `EXTERNAL`, `AMBIGUOUS`, `UNSUPPORTED`, `INCOMING`, `ALL`, `FILE_LEVEL` null `sourceSymbol`, out-of-range fallback count, cross-version `404` | Protected by `/api/v1/**` rule |
| I. `GET .../dependencies` | Default params, `limit=0`/`201` `400`, `INCOMING`+`CALLS`+`limit=200` `200` | Provenance/confidence/weight, multi-span evidence, `edgeType` filter, `limit=1` truncation flag, empty symbol, cross-repo & cross-version `404`, HTTP JSON serialization | Protected by `/api/v1/**` rule |

---

## 5. Defects Discovered & Fixes Made

| # | Severity | Defect Discovered | Narrow Fix Applied |
|---|---|---|---|
| 1 | Medium | **Pagination integer overflow -> 500:** Passing huge `page` (e.g. `2147483647`) caused `int offset = page * size` in `RepositoryExplorerJdbcRepository` to overflow negative, producing a PostgreSQL `OFFSET must not be negative` `DataAccessException` (`500` instead of `400`). | Added `(long) page * size > Integer.MAX_VALUE` validation in `RepositoryExplorerService.validatePaging`, throwing `IllegalArgumentException` (`400 Bad Request`). Verified by `RepositoryExplorerControllerTest`. |
| 2 | Medium | **Malformed query parameter type -> 500:** Requests like `?page=not-a-number` raised `MethodArgumentTypeMismatchException`, which bypassed `IllegalArgumentException` and fell into `GlobalExceptionHandler.handleUnexpected(Exception)` returning `500 Internal Server Error`. | Added `@ExceptionHandler(MethodArgumentTypeMismatchException.class)` returning `400 Bad Request` (`ProblemDetail`) in `GlobalExceptionHandler.java`. Verified by `RepositoryExplorerControllerTest`. |
| 3 | Medium (Test Security Isolation) | **`.env` flag leaked into `@ActiveProfiles("test")`:** `application.yml` imports `../../.env`, which sets `QUILL_API_PUBLIC_READ_ENABLED=true`. Because `application-test.yml` did not explicitly set `quill.api.public-read-enabled: false`, test contexts exposed `/api/v1/**` unauthenticated instead of testing the fail-closed default. | Explicitly set `quill.api.public-read-enabled: false` in `apps/backend/src/test/resources/application-test.yml` and added `shouldDenyUnauthenticatedExplorerRoutesWhenPublicReadDisabled()` in `QuillBackendContextIT`. |

---

## 6. Outstanding Risks

1. **Authentication & RBAC Not Implemented (Blocker for External / Multi-Tenant Production):** Private repository code intelligence is readable without authentication whenever `quill.api.public-read-enabled=true`, and `SPRING_PROFILES_ACTIVE` defaults to `local` in `application.yml` if omitted at launch.
2. **Pre-existing Sibling Overflow in `RepositoryReadJdbcRepository`:** Outside Phase 3A.1 scope, `RepositoryReadJdbcRepository.listRepositories` still computes `int offset = page * size` without an overflow check and does not escape `%`/`_` in search `q`.
3. **Silent Per-Edge Evidence Span Cap (`20`):** `SymbolDependencyEdgeDto` returns up to `20` resolved evidence spans per edge without an `evidenceSpansTruncated` boolean flag (acceptable for MVP; consider adding if UI renders exact span counts).
4. **`analysis_jobs.error_message` Visibility:** `VersionAnalysisJobInfo` surfaces persisted `error_message`; worker error persistence should remain free of raw stack traces or URLs with credentials.

---

## 7. Final Verification & Approval Recommendation

### Build & Test Execution (`.\mvnw.cmd clean verify -T 1C`)
- **Modules:** `7/7` `BUILD SUCCESS` (`01:04 min` wall clock)
- **Checkstyle:** `0` violations across all 7 modules
- **Unit Tests (Surefire):** `106` passed (`quill-code-indexer`: `49`, `quill-dependency-graph`: `8`, `quill-hybrid-retrieval`: `2`, `quill-review-engine`: `2`, `quill-backend`: `21`, `quill-workers`: `24`), `0` failed, `0` errors, `0` skipped
- **Integration Tests (Failsafe + PostgreSQL 17 Testcontainers):** `46` passed (`quill-backend`: `26`, `quill-workers`: `20`), `0` failed, `0` errors, `0` skipped

### Recommendation
**APPROVED FOR LOCAL / SINGLE-USER PHASE 3A.2 FRONTEND INTEGRATION** behind `quill.api.public-read-enabled=true` (local dev profile), with **PRODUCTION EXTERNAL DEPLOYMENT BLOCKED** until GitHub user authentication, `repository_connections` authorization, and removal of the `local` profile default in `application.yml` are implemented.
