# Quill — Phase P0.3 Manual Acceptance Test Report

**Date:** 2026-12-20  
**Project Root:** `C:\Users\rehan\Quill`  
**Stack Tested:** Spring Boot `QuillBackendApplication` (port `8081`, profile `local`), `QuillWorkersApplication`, Docker PostgreSQL 17.12 (`pgvector/pgvector:pg17`), Redis `7-alpine`, live GitHub API (`https://api.github.com`), and live GitHub Git HTTPS transport.

---

## 1. Configuration & Live GitHub App Verification

All local configuration checks verified presence and validity without logging or printing secrets:

| Check | Result |
|---|---|
| `GITHUB_APP_ID` | Set (non-blank) |
| `GITHUB_APP_SLUG` | Set (`quill-dev-local`) |
| `GITHUB_APP_PRIVATE_KEY_PATH` | Set; `.pem` file exists with PKCS#8 header (`-----BEGIN PRIVATE KEY-----`) and successfully parsed by `HttpGitHubInstallationTokenClient` |
| `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, `GITHUB_WEBHOOK_SECRET` | All set |
| GitHub API Base URI | `https://api.github.com` (`HttpGitHubInstallationTokenClient.DEFAULT_API_BASE_URI`) |
| Backend `/api/v1/github/status` | `configured: true`, `missingConfiguration: []`, installation `195273781` (`RehanIslam09`, `USER`, `status: ACTIVE`) |
| Live `GET /app/installations/195273781` | `HTTP 200`, `app_slug=quill-dev-local`, `repository_selection=all`, `suspended_at=null`, `permissions={"contents":"read","metadata":"read","pull_requests":"write"}` |
| Live `GET /api/v1/github/installations/195273781/repositories` | Listed `79` accessible repositories (`17` private repositories) |

---

## 2. End-to-End Private Repository Clone & Indexing

Selected private Java repository connected through the normal onboarding API workflow:

- **Repository:** `RehanIslam09/SST-Java---Assignment` (`is_private = true`, `github_repo_id = 1065082805`, `repository_id = 405f3790-af8f-493c-864d-56b6de83d734`)
- **Triggered Request:** `POST http://localhost:8081/api/v1/github/installations/195273781/repositories/select` with `{"githubRepositoryIds":[1065082805]}`
- **Response:** `repositoriesConnected: 1`, `indexingJobsCreated: 1`, `repositoryIds: ["405f3790-af8f-493c-864d-56b6de83d734"]`

### Verification Results

1. **Installation Resolution & Token Authentication:** Worker resolved `repositories.installation_id` (`ca5e209d-b71e-4111-8397-201708f94664` -> `github_installation_id = 195273781`, `ACTIVE`), obtained a short-lived installation token (`GitHubInstallationToken[token=***, expiresAt=...]`) via `HttpGitHubInstallationTokenClient` / `CachingGitHubInstallationTokenProvider`, and supplied `GitCredentials("x-access-token", ...)` to `JGitRepositoryClient` via `GitHubAppCredentialProvider`.
2. **Clone & Exact Commit Checkout:**
   - Workspace created in sandbox (`WORKSPACE_SANDBOX_ROOT`) under `repositories/405f3790-af8f-493c-864d-56b6de83d734`.
   - `git rev-parse HEAD` confirmed exact checked-out commit SHA: **`53d8293d2b0beba48cae6df252619ed3dae685c4`**.
   - `.git/config` remote URL verified clean (`https://github.com/RehanIslam09/SST-Java---Assignment.git`) with zero embedded credentials.
   - Workspace metadata retained in lifecycle state `state=READY` for future `fetchUpdates` workspace reuse per `RepositoryWorkspaceManager`.
3. **Database & API Persistence Outcome:**
   - `analysis_jobs` (`c20f0be3-2b5a-483e-b80b-139f6c13479f`): `job_type = INDEX_REPOSITORY`, `target_sha = 53d8293d2b0beba48cae6df252619ed3dae685c4`, `status = COMPLETED`, `attempt_count = 1`.
   - `repository_versions` (`7fe5d859-7d35-4b02-ac1a-4850f2e981bd`): `index_status = READY`, `indexed_at = 2026-12-20 17:18:34.376625+00`.
   - Persisted code intelligence verified in PostgreSQL and `GET /api/v1/repositories`: `4` files (`4` Java files), `13` symbols, `212` symbol references (`4` resolved, `133` unresolved, `75` external), and `4` dependency edges.

---

## 3. Sanitized Worker Log Excerpts

```text
2026-12-20T17:18:12.383Z INFO  [main] d.q.w.e.WorkerLifecycleService - Started Quill worker consumer and sweeper queueKey=quill:jobs:notify
2026-12-20T17:18:30.622Z INFO  [quill-worker-consumer] d.q.w.execution.WorkerJobExecutor - Claimed jobId=c20f0be3-2b5a-483e-b80b-139f6c13479f jobType=INDEX_REPOSITORY attempt=1 workerId=worker-256b0d49-97df-4b79-befe-cb08b4200cd4
2026-12-20T17:18:34.180Z INFO  [quill-worker-consumer] d.q.w.i.RepositoryIngestionService - Acquired workspace and verified revisions repositoryId=405f3790-af8f-493c-864d-56b6de83d734 revisionId=null reused=false
2026-12-20T17:18:34.226Z INFO  [quill-worker-consumer] d.q.w.discovery.FileDiscoveryService - Discovered and persisted files repositoryId=405f3790-af8f-493c-864d-56b6de83d734 versionId=7fe5d859-7d35-4b02-ac1a-4850f2e981bd total=4 indexable=4 excluded=0 ms=7
2026-12-20T17:18:34.286Z INFO  [quill-worker-consumer] d.q.w.ast.JavaAstExtractionService - AST extraction finished jobId=c20f0be3-2b5a-483e-b80b-139f6c13479f javaFiles=4 batches=1 parsed=4 errors=0 limited=0 failed=0 cancelled=0 ms=56
2026-12-20T17:18:34.375Z INFO  [quill-worker-consumer] d.q.w.r.WorkerReferenceResolutionService - Resolved and persisted references versionId=7fe5d859-7d35-4b02-ac1a-4850f2e981bd total=212 resolved=4 unresolved=133 ambiguous=0 external=75 unsupported=0 edgesPersisted=4
2026-12-20T17:18:34.379Z INFO  [quill-worker-consumer] d.q.w.e.RepositoryIndexingOrchestrator - Completed indexing jobId=c20f0be3-2b5a-483e-b80b-139f6c13479f jobType=INDEX_REPOSITORY repoId=405f3790-af8f-493c-864d-56b6de83d734 versionId=7fe5d859-7d35-4b02-ac1a-4850f2e981bd status=READY headSha=53d8293d2b0beba48cae6df252619ed3dae685c4 discovered=4 indexable=4 javaEligible=4 parsed=4 parsedErrors=0 failedAst=0 limitedAst=0 consumerFailures=0 unreadable=0 refsTotal=212 resolvedRefs=4 edges=4
2026-12-20T17:18:34.385Z INFO  [quill-worker-consumer] d.q.w.execution.WorkerJobExecutor - Completed jobId=c20f0be3-2b5a-483e-b80b-139f6c13479f jobType=INDEX_REPOSITORY workerId=worker-256b0d49-97df-4b79-befe-cb08b4200cd4
```

Secret-leak scan across backend (`task-2866.log`) and worker (`task-2875.log`) output for `ghs_`, `ghu_`, `gho_`, `BEGIN PRIVATE KEY`, and JWT prefixes (`eyJ...`) returned **`0` matches**.

---

## 4. Failure Scenarios & Defect Discovered

### Live & Safe Failure Checks

| Scenario | How Verified | Observed Outcome |
|---|---|---|
| Missing / unauthorized installation ID (`999999999`) | Live `HttpGitHubInstallationTokenClient` call to `api.github.com` | `INSTALLATION_NOT_FOUND` (`retryable=false`), sanitized message, zero secret leakage |
| Invalid GitHub App ID (`999999999` with real `.pem`) | Live `HttpGitHubInstallationTokenClient` call to `api.github.com` | `INSTALLATION_NOT_FOUND` (`retryable=false`), zero JWT/key leakage |
| Missing PEM file path (`C:\nonexistent\missing.pem`) | `HttpGitHubInstallationTokenClient` validation | `NOT_CONFIGURED` (`retryable=false`), `missingConfiguration=[GITHUB_APP_PRIVATE_KEY_PATH]` |
| Repository inaccessible to installation (`nonexistent-private-quill-check.git`) | Live `JGitRepositoryClient` clone with minted installation token | Initially misclassified (see defect below); after fix: `INVALID_REMOTE_URL` (`retryable=false`), `containsToken=false` |
| Public repository unauthenticated fallback (`RehanIslam09/VR-World-Website`) | Live `JGitRepositoryClient.cloneRepository(..., Optional.empty())` | Cloned cleanly (`HEAD=384203d05d22159bea683b52a75e140d4934ea77`) |
| Inactive installation (`SUSPENDED` / `DELETED`) | Non-destructive unit/IT verification (`GitHubAppCredentialProviderTest`, `PrivateGitHttpAuthenticationIT`) | Fail-closed `AUTHENTICATION_FAILED` (`attempt_count=1`, zero Git network attempts, no unauthenticated fallback) |

### Concrete Defect Discovered & Fixed
- **Defect:** During live manual failure testing against `https://github.com/RehanIslam09/nonexistent-private-quill-check.git` with a valid installation token, JGit threw `org.eclipse.jgit.api.errors.InvalidRemoteException` (subclass of `GitAPIException`, not `TransportException`). `JGitRepositoryClient` fell into `catch (GitAPIException ex)` and misclassified an inaccessible/missing remote repository as `FailureKind.CORRUPTED_WORKSPACE` (`retryable=true`).
- **Fix Applied (`engines/code-indexer/.../JGitRepositoryClient.java`):** Added explicit `catch (InvalidRemoteException ex)` handlers in `cloneRepository`, `fetchUpdates`, and `fetchStandardBranchesOnly` throwing non-retryable `FailureKind.INVALID_REMOTE_URL` with a sanitized message (`remote is inaccessible or does not exist`).
- **Post-Fix Regression Validation:** Re-ran `.\mvnw.cmd clean verify -T 1C` across all **7 modules** (`BUILD SUCCESS`, `0` Checkstyle violations, `100` unit tests + `40` integration tests passed) and re-verified the live inaccessible-repository check (`INACCESSIBLE_REPO=INVALID_REMOTE_URL retryable=false containsToken=false`).

---

## 5. Limitations & Untested Scenarios

- **Production Installation Revocation / Suspension:** Real GitHub App installation `195273781` was not revoked or suspended in GitHub or mutated in PostgreSQL to preserve production/local dev state; inactive installation fail-closed handling relies on automated unit and Testcontainers/HTTP Git integration tests (`GitHubAppCredentialProviderTest` and `PrivateGitHttpAuthenticationIT`).
- **Existing Pre-P0.2 Row in `repositories`:** Earlier repository `RehanIslam09/VR-World-Website` (`81aca5a9-b925-426f-99d9-a65d2b86429c`) still holds its pre-existing `FAILED` job from Phase 1E (`Unsupported jobType in Phase 1E: INDEX_REPOSITORY`) untouched; it was not re-triggered.
- **Note on Running `spring-boot:run` After Engine Edits:** Local `apps/backend` and `apps/workers` Maven runs resolve workspace engine dependencies from the local `.m2` snapshot repository unless `-am install` has installed updated engine JARs (`engines/*` were installed cleanly before launching backend/workers).
