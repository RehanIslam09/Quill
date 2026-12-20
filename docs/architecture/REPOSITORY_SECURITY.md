# Repository Ingestion Security

> **Status:** Phase 2A — Implemented

---

## 1. Threat Model & Mitigations
- **Untrusted Remote URLs (`RemoteRepositoryValidator`):**
  - Default production policy allows **HTTPS only** (`https://...`).
  - Rejects `file://`, `http://`, `ssh://`, `git://`, local paths (`/..`, `C:\..`, `\\..`), and embedded URL credentials (`user:token@host`).
- **Path Traversal & Filesystem Containment (`WorkspacePathGuard`):**
  - Rejects repository keys not matching `^[a-zA-Z0-9_-]{1,64}$` (never uses raw `repository.full_name` in paths).
  - Resolves and normalizes all paths against `workspaceRoot.toAbsolutePath().normalize()`.
  - `deleteRecursivelyWithinRoot()` refuses to delete `workspaceRoot` itself, checks containment on every visited entry, and deletes symbolic links directly without following targets outside the root.
- **No Code Execution:** JGit performs pure-Java Git transport/checkout with `setCloneSubmodules(false)`; no shell commands, Git hooks, Maven/Gradle builds, or repository scripts are executed.
- **Credential Hygiene (`GitCredentialProvider`):**
  - Phase 2A uses `UnauthenticatedGitCredentialProvider` for public repositories; private repositories fail fast with non-retryable `AUTHENTICATION_FAILED`.
  - `GitCredentials.toString()` masks tokens (`***`), and exception messages never embed tokens or credentials.

## 2. Known Security Limitations
- Fork-based PRs where `head_sha` is not reachable via the base repository's `refs/pull/*/head` require GitHub App installation token / fork remote support in a later phase.
- Disk quotas per workspace (`MAX_REPO_SIZE_MB`) are not yet enforced during JGit pack streaming.
