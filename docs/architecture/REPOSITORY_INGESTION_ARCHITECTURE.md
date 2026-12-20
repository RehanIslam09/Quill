# Repository Ingestion Architecture

> **Status:** Phase 2A — Implemented & Verified

---

## 1. Git Library Decision: Eclipse JGit `7.8.0.202609011348-r`
Quill uses **Eclipse JGit** (`org.eclipse.jgit`) inside `engines/code-indexer` behind `GitRepositoryClient`:
- Pure Java 21 execution—eliminates OS `git` CLI process spawning and command-injection surfaces.
- Explicitly disables submodules (`setCloneSubmodules(false)`) and never executes Git hooks or repository scripts.
- Keeps `engines/code-indexer` framework-light (no Spring runtime dependency).

---

## 2. Controlled Workspace Layout
```text
<quill.workspace.root>/
├── locks/
│   └── <repository-uuid>.lock
└── repositories/
    └── <repository-uuid>/
        ├── .git/
        ├── .quill-workspace.properties
        └── <checked-out working tree>
```

Configuration (`apps/workers/src/main/resources/application.yml`):
- `quill.workspace.root` (`WORKSPACE_SANDBOX_ROOT`)
- `quill.workspace.max-concurrent-operations` (`WORKSPACE_MAX_CONCURRENT_OPS`, default `4`)
- `quill.workspace.cleanup-enabled` (`WORKSPACE_CLEANUP_ENABLED`, default `true`)
- `quill.workspace.lock-timeout-seconds` (`WORKSPACE_LOCK_TIMEOUT_SECONDS`, default `60`)

---

## 3. Acquisition & Exact Revision Flow
1. `RepositoryIngestionService` loads `PrIngestionContext` (`repositoryId`, `fullName`, `baseSha`, `headSha`).
2. `RemoteRepositoryValidator` validates `repositoryId` and `https://github.com/<fullName>.git`.
3. `RepositoryWorkspaceManager.acquireWorkspace()` acquires concurrency permit + per-repository lock:
   - **Valid existing repo** (`.git` present + `origin` URL matches): fetches updates (`reused = true`). If corrupted, deletes and cleanly reclones.
   - **New or incomplete repo**: cleans partial directory, marks `CREATING`, and clones with `--no-checkout`.
4. `GitRevisionResolver` verifies `baseSha` exists locally (fetching if missing) and checks out `headSha` as detached `HEAD`, asserting `HEAD` matches the exact 40-char SHA—never substituting branch tips.
5. Returns `RepositoryIngestionResult` (omitting raw filesystem paths) for Phase 2B indexing.
