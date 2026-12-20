# Phase 2A Final Architecture Audit

> **Status:** Audit Complete — Verified via `.\mvnw.cmd clean verify`

This audit evaluates Phase 2A across workspace locking and reader safety, base/head revision isolation, SSRF and remote URL security, and fork PR readiness.

---

## 1. Workspace Locking & Reader Safety

### Lifecycle Trace
`ANALYZE_PR` job → `WorkerJobExecutor` → `AnalyzePrPlaceholderHandler` → `RepositoryIngestionService` → `RepositoryWorkspaceManager` → `AcquiredWorkspace`

### Findings
- **Lock Acquisition & Release:** `RepositoryWorkspaceManager.acquireWorkspace()` acquires an intra-JVM `ReentrantLock` + OS-level `FileChannel.lock()` (`FileChannelWorkspaceLockProvider`) and a `Semaphore(maxConcurrentOperations)` permit.
- **Confirmed Issue #1 (Premature Lock Release for Phase 2B Readers):** `RepositoryIngestionService.ingestForPullRequestJob()` previously closed `AcquiredWorkspace` inside a `try-with-resources` block before returning `RepositoryIngestionResult`. Once Phase 2B (`code-indexer`) reads files from the workspace, another job targeting the same `repositoryId` could acquire the lock and run `git reset --hard <other_sha>` concurrently.
  - **Fix Implemented:** Added `RepositoryIngestionService.acquireForPullRequestJob(ClaimedWorkerJob)` returning an `AutoCloseable` `PrWorkspaceLease` that holds `AcquiredWorkspace` (and its lock) open across the entire Phase 2B read/indexing lifecycle.
- **Worker Crash Recovery:** If a worker JVM crashes, the OS kernel automatically releases `FileChannel.lock()`. The workspace metadata (`.properties` under `metadata/`) may remain `IN_USE`, which `acquireWorkspace()` safely overwrites or recovers on next acquisition.
- **Multi-Process Safety:** `FileChannel.lock()` protects threads and co-located OS processes sharing a local filesystem. Separate worker containers with isolated ephemeral disks do not share workspaces; a shared NFS mount would require a Redis distributed lock (not needed for the current single-host/ephemeral-disk architecture).

---

## 2. Base & Head Revision Isolation

- **Implemented:** `GitRevisionResolver` validates both `baseSha` and `headSha` as strict 40-char hex SHAs, fetches if missing, verifies `baseSha` exists in the object database (`RevWalk.parseCommit`), and checks out `headSha` via `git reset --hard` + `git clean -fd`, verifying `HEAD` matches `headSha`.
- **Limitation for Base-vs-Head Diffing:** Because one working tree holds `headSha` at a time, a future base-vs-head diff engine must either:
  1. Read `headSha` from the working tree and `baseSha` from JGit's object database (`RevTree`/`TreeWalk`), **or**
  2. Use `PrWorkspaceLease.workspaceLease().checkoutExactRevision(baseSha)` then `checkoutExactRevision(headSha)` sequentially while holding the `PrWorkspaceLease` lock.

---

## 3. SSRF & Remote URL Security

### Already Implemented (Pre-Audit)
- HTTPS-only scheme enforcement in production (`RemoteRepositoryValidator`), rejecting `file://`, `http://`, `ssh://`, `git://`, local filesystem paths, embedded URL credentials (`user:pass@host`), and non-UUID/unsafe repository keys (`WorkspacePathGuard`).

### Confirmed Issue #2 (Missing SSRF IP/DNS Validation)
- **Gap:** `RemoteRepositoryValidator` previously accepted `https://localhost/...`, `https://127.0.0.1/...`, `https://169.254.169.254/...` (cloud metadata), and RFC 1918 private IPs, and did not resolve DNS.
- **Fix Implemented:** `RemoteRepositoryValidator.validateHostNotProhibited()` now rejects `localhost`, `.localhost`, `.local`, `.internal`, resolves `InetAddress.getAllByName(host)`, and blocks loopback, any-local, link-local (`169.254.0.0/16`), site-local (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), CGNAT (`100.64.0.0/10`), multicast, and IPv6 ULA (`fc00::/7`).
- **Residual Limitations (Not Enforced by JGit Default Transport):**
  - **DNS Rebinding:** A malicious DNS server returning a public IP during `validateRemoteUri()` and `127.0.0.1` when JGit connects is not blocked without a custom `SocketFactory` / `HttpConnectionFactory`.
  - **HTTP Redirects:** JGit's default `HttpURLConnection` transport follows `302` redirects without re-validating redirect target IPs. A custom JGit `HttpConnectionFactory` disabling redirects is recommended when arbitrary non-GitHub URLs are ever supported.

---

## 4. Fork PR Readiness

- **Current Behavior:** `RemoteUrlResolver` resolves `https://github.com/<repositories.full_name>.git` (the base repository). `JGitRepositoryClient.fetchUpdates()` fetches `refs/heads/*` and `refs/pull/*/head`, which resolves GitHub fork PR heads when `refs/pull/<n>/head` exists on the base repository.
- **Gap:** If a fork PR's `headSha` is not reachable via `refs/pull/*/head` (e.g., deleted/retargeted ref or non-GitHub host), `GitRevisionResolver` throws `REVISION_NOT_FOUND`.
- **Required Future Extension:** Add optional `head_repository_full_name` on `pull_request_revisions`, resolve a secondary fork remote URL when `head_repository_full_name <> repositories.full_name`, and pass short-lived GitHub App installation tokens via `GitCredentialProvider` for private repositories/forks.
