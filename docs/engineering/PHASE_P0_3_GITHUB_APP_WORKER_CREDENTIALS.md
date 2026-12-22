# Quill Engineering Report — Phase P0.3 GitHub App Worker Credentials

**Project:** Quill (`C:\Users\rehan\Quill`)  
**Scope:** Shared GitHub App installation-token authentication, worker `GitCredentialProvider` wiring, in-memory token caching, JGit origin/redirect hardening, and automated test verification.

---

## 1. Original Credential Handoff Problem

Prior to P0.3:
- `WorkspaceConfiguration.gitCredentialProvider()` wired `UnauthenticatedGitCredentialProvider`, which unconditionally returned `Optional.empty()`. Consequently, workers could not clone or fetch private GitHub repositories (`AUTHENTICATION_FAILED` from remote HTTPS transport).
- `apps/backend` already contained RS256 App JWT signing and installation token minting in `GitHubAppClient.createInstallationAccessToken(long)`, but the method was `private` inside `apps/backend`, and `apps/workers` intentionally has no dependency on `apps/backend`.
- `apps/workers/src/main/resources/application.yml` did not expose `quill.github.app-id` or `quill.github.private-key-path`, and `WorkerJobRepository` lacked a query resolving `repositories.installation_id -> github_installations.github_installation_id`.

---

## 2. Shared Module Architecture

To allow both `apps/backend` and `apps/workers` to reuse GitHub App authentication without creating circular dependencies or adding Spring to engine modules:

- Placed the pure-Java token client and cache inside the existing `quill-code-indexer` module under `dev.quill.engine.indexer.git.github` (which already owns `GitCredentialProvider`, `GitCredentials`, `RemoteRepositoryValidator`, and `JGitRepositoryClient`).
- Kept the existing **7-module Maven reactor** intact (`quill-parent`, `quill-code-indexer`, `quill-dependency-graph`, `quill-hybrid-retrieval`, `quill-review-engine`, `quill-backend`, `quill-workers`).
- Added Spring-managed `com.fasterxml.jackson.core:jackson-databind` to `engines/code-indexer/pom.xml` for compliant JSON parsing of GitHub's `/access_tokens` responses; reused JDK `java.net.http.HttpClient`, `java.security` (`SHA256withRSA`), and `PKCS8EncodedKeySpec`.
- Refactored `apps/backend/.../GitHubAppClient` to delegate RS256 JWT minting (`createAppJwt()`) and installation access-token generation (`createInstallationAccessToken(long)`) to `HttpGitHubInstallationTokenClient`, preserving all existing backend behavior and exception contracts.

### Shared Auth Components (`engines/code-indexer`)
- `GitHubInstallationTokenClient`: Interface (`isConfigured()`, `missingConfiguration()`, `createAppJwt()`, `createInstallationAccessToken(long)`).
- `GitHubInstallationToken`: Record `(String token, Instant expiresAt)` with pre-expiry check (`isExpiredOrExpiring(Instant, Duration)`) and masked `toString()` (`token=***`).
- `GitHubAppTokenException`: Typed exception with `ErrorKind` (`NOT_CONFIGURED`, `INVALID_PRIVATE_KEY`, `INSTALLATION_NOT_FOUND`, `AUTHENTICATION_FAILED`, `INVALID_RESPONSE`, `RATE_LIMITED`, `TRANSIENT_API_ERROR`) and `isRetryable()`.
- `HttpGitHubInstallationTokenClient`: Reads `GITHUB_APP_ID` and PKCS#8 PEM file (`GITHUB_APP_PRIVATE_KEY_PATH`), signs short-lived RS256 App JWTs (`iat = now - 60s`, `exp = now + 540s`), calls `POST https://api.github.com/app/installations/{id}/access_tokens` with `HttpClient.Redirect.NEVER`, validates JSON `token` and non-expired ISO-8601 `expires_at`, and classifies HTTP/transport failures without leaking secrets or response bodies.
- `CachingGitHubInstallationTokenProvider`: Thread-safe per-installation token cache.

---

## 3. Token Generation Flow

```text
Worker Job / JGit Operation
   ↓
RepositoryWorkspaceManager.acquireWorkspace / fetchUpdates
   ↓
GitHubAppCredentialProvider.resolveCredentials(repositoryId, remoteUri)
   ↓
1. RemoteRepositoryValidator validates scheme, host, and IP (SSRF check)
2. WorkerJobRepository.loadRepositoryGitAuthContext(repositoryId)
   └─ SELECT r.id, r.is_private, r.status, gi.id, gi.github_installation_id, gi.status
      FROM repositories r JOIN github_installations gi ON gi.id = r.installation_id
      WHERE r.id = ?
3. Verify repository not PENDING_DELETE and installation status == 'ACTIVE'
4. CachingGitHubInstallationTokenProvider.createInstallationAccessToken(githubInstallationId)
   └─ Cache hit? (expiresAt > now + 5m) -> return cached GitHubInstallationToken
   └─ Cache miss -> per-installation lock -> HttpGitHubInstallationTokenClient
      └─ Sign RS256 JWT with PKCS#8 key -> POST /app/installations/{id}/access_tokens
      └─ Parse token + expires_at -> store in memory -> return token
5. Return Optional.of(new GitCredentials("x-access-token", token))
   ↓
JGitRepositoryClient passes CredentialsProvider (origin-scoped) to clone/fetch commands
```

---

## 4. Repository Installation Lookup

Added `WorkerJobRepository.RepositoryGitAuthContext` and `loadRepositoryGitAuthContext(UUID repositoryId)`:
- Parameterized SQL query joining `repositories r` and `github_installations gi` strictly by `repositories.id = ?`.
- Retrieves `repository_id`, `is_private`, `repository_status`, `installation_internal_id`, `github_installation_id`, and `installation_status`.
- Never trusts installation IDs supplied by job payloads or client parameters without database verification.

---

## 5. Credential Provider Behavior

Implemented `GitHubAppCredentialProvider implements GitCredentialProvider` and wired it into `WorkspaceConfiguration` alongside `CachingGitHubInstallationTokenProvider`:

| Scenario | Behavior | Failure Classification |
|---|---|---|
| Local `file://` URI (test-only validator) | Returns `Optional.empty()` | — |
| Non-`https` or non-`github.com` remote host | Rejected before DB/token lookup | `INVALID_REMOTE_URL` (non-retryable) |
| Unknown/null repository or missing installation | Rejected fail-closed | `AUTHENTICATION_FAILED` (non-retryable) |
| `PENDING_DELETE` repository | Rejected fail-closed | `AUTHENTICATION_FAILED` (non-retryable) |
| Inactive installation (`SUSPENDED` / `DELETED`) | Rejected fail-closed (no anonymous fallback) | `AUTHENTICATION_FAILED` (non-retryable) |
| Public repository (`is_private = false`) + unconfigured App | Returns `Optional.empty()` | — |
| Public/private repo + `ACTIVE` installation + configured App | Returns `Optional.of(GitCredentials("x-access-token", token))` | — |
| Private repo (`is_private = true`) + unconfigured App | Rejected fail-closed | `AUTHENTICATION_FAILED` (non-retryable) |
| Rate-limited (`403`/`429`) or transient API/network error | Propagated without anonymous fallback | `TRANSIENT_NETWORK_ERROR` (retryable) |
| Invalid key / `401` / `403` permission / `404` / bad token JSON | Propagated without anonymous fallback | `AUTHENTICATION_FAILED` (non-retryable) |

---

## 6. Token Caching & Expiry Policy

`CachingGitHubInstallationTokenProvider` enforces:
- **Isolation:** Cache keyed strictly by `long installationId` in a `ConcurrentHashMap`; tokens are never shared across installations.
- **Proactive Expiry:** Uses the exact `expires_at` timestamp returned by GitHub and refreshes proactively when remaining lifetime enters `DEFAULT_REFRESH_SAFETY_MARGIN` (`5 minutes`). Already-expired responses are rejected (`INVALID_RESPONSE`) and never cached.
- **Single-Flight Refresh:** Uses a per-installation monitor lock (`ConcurrentHashMap<Long, Object>`) with double-checked lookup so concurrent worker threads requesting the same installation trigger only one GitHub `/access_tokens` call.
- **In-Memory Only:** Tokens are never persisted to PostgreSQL or Redis and are masked in `toString()`.

---

## 7. Security Protections

- **No Token Leakage:** Private keys, JWTs, access tokens, and raw HTTP error bodies are never logged or embedded in exception messages; `GitCredentials.toString()`, `GitHubInstallationToken.toString()`, and `CachingGitHubInstallationTokenProvider.toString()` mask all sensitive fields.
- **No Tokens in Remote URLs:** Credentials are passed only via JGit's `CredentialsProvider` in memory; repository remotes remain clean `https://github.com/<owner>/<repo>.git` URLs.
- **HTTP Client Redirect Protection:** `HttpGitHubInstallationTokenClient` uses `HttpClient.Redirect.NEVER` so App JWTs are never forwarded across redirects.
- **JGit SSRF & Origin Scoping (`JGitRepositoryClient`):**
  - Wrapped `TransportHttp.getHttpConnectionFactory()` in `ValidatingHttpConnectionFactory`, calling `RemoteRepositoryValidator.validateRemoteUri(url.toString())` before opening any HTTP connection.
  - Wrapped JGit's `CredentialsProvider` in `hostScopedCredentialsProvider(expectedRemoteUri, creds)` verifying exact scheme, host, and port match before releasing credentials.
  - Updated `classifyTransportException` so JGit-blocked redirects (`Redirection blocked: ... not allowed`) fail permanently as `FailureKind.INVALID_REMOTE_URL`.

---

## 8. Tests & Exact Results

### Verification Scope Distinction
- **Mocked / Local HTTP Stub API Tests (`HttpGitHubInstallationTokenClientTest`, `CachingGitHubInstallationTokenProviderTest`, `GitHubAppCredentialProviderTest`):** Exercise RSA key loading, RS256 signature verification, HTTP error/rate-limit handling, cache reuse/refresh, concurrent single-flight refresh, and database-context failure mapping without calling `api.github.com`.
- **Controlled Smart HTTP Git Integration Tests (`PrivateGitHttpAuthenticationIT`):** Spin up an in-process JGit `UploadPack` Smart HTTP server (`com.sun.net.httpserver.HttpServer`) enforcing HTTP Basic auth (`x-access-token:<token>`) alongside a local stub GitHub `/access_tokens` endpoint, running full worker jobs against Testcontainers PostgreSQL 17 and Redis (`clonesAndRefetchesPrivateRepoWithInstallationTokenAndReusesCache`, `failsClosedForInactiveInstallationOnPrivateRepository`, `blocksSsrfRedirectToMetadataIpBeforeSendingCredentials`).
- **Live GitHub Verification:** Not executed in automated CI/tests (no test credentials or live private GitHub test repository remote configured in test profile); see Section 9 for manual end-to-end verification steps.

### Exact Maven Results
1. `.\mvnw.cmd -pl apps/backend -am test` — **BUILD SUCCESS**:
   - `quill-code-indexer`: `49` passed, `0` failed, `0` skipped
   - `quill-dependency-graph`: `8` passed, `0` failed, `0` skipped
   - `quill-hybrid-retrieval`: `2` passed, `0` failed, `0` skipped
   - `quill-review-engine`: `2` passed, `0` failed, `0` skipped
   - `quill-backend`: `15` passed, `0` failed, `0` skipped
2. `.\mvnw.cmd -pl apps/workers -am test` — **BUILD SUCCESS**:
   - Engine modules (`49 + 8 + 2 + 2`): `61` passed, `0` failed, `0` skipped
   - `quill-workers`: `24` passed (`GitHubAppCredentialProviderTest`: `7`, `WorkerJobExecutorTest`: `6`, `RepositoryIndexingOrchestratorTest`: `4`, `JavaAstExtractionServiceTest`: `3`, `IndexRepositoryHandlerTest`: `2`, `ReferenceKeyAndEdgeMappingTest`: `2`), `0` failed, `0` skipped
3. `.\mvnw.cmd clean verify -T 1C` — **BUILD SUCCESS** across all **7 modules** (`58.566 s` wall clock):
   - **Checkstyle:** **0 violations** across all 7 modules.
   - **Unit Tests (Surefire):** **100 passed**, `0` failed, `0` errors, `0` skipped.
   - **Integration Tests (Failsafe + Testcontainers):** **40 passed**, `0` failed, `0` errors, `0` skipped (`20` in `quill-backend`, `20` in `quill-workers` including `PrivateGitHttpAuthenticationIT` `3/3`).
   - **Grand Total:** **140 tests (100 unit + 40 integration), 0 failures, 0 errors, 0 skipped.**

---

## 9. Manual Real GitHub Verification Instructions

1. Ensure `.env` sets valid `GITHUB_APP_ID`, `GITHUB_APP_PRIVATE_KEY_PATH` (PKCS#8 `.pem` file), `GITHUB_APP_SLUG`, `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, and `GITHUB_WEBHOOK_SECRET`.
2. Start PostgreSQL and Redis via `docker compose up -d`.
3. Start backend (`.\mvnw.cmd -pl apps/backend spring-boot:run`) and workers (`.\mvnw.cmd -pl apps/workers spring-boot:run`).
4. Connect a GitHub installation with access to a private repository via `/connect` and trigger repository selection (`INDEX_REPOSITORY`).
5. Confirm worker logs report workspace acquisition and indexing completion (`status=READY`) without printing any tokens, and query `repository_versions` (`index_status = 'READY'`, `indexed_at IS NOT NULL`) plus `files`/`symbols`/`symbol_references`.

---

## 10. Known Limitations

- **GitHub Enterprise Server Custom Hosts:** `GitHubAppCredentialProvider` defaults `allowedHosts` to `github.com` and `HttpGitHubInstallationTokenClient` defaults API base URI to `https://api.github.com`; custom enterprise hosts are not yet exposed via configuration properties.
- **On-Demand Refresh After External Token Revocation:** Cached installation tokens remain in memory until `expiresAt - 5m` unless explicitly invalidated; if a user revokes an installation on GitHub mid-window, subsequent JGit operations fail with `AUTHENTICATION_FAILED` until either cache expiry or installation status update.
- **Non-GitHub Hosting Providers:** Non-GitHub remotes (`https://gitlab.com/...`, `ssh://...`) are intentionally rejected by `GitHubAppCredentialProvider` and `RemoteRepositoryValidator`.
