# Git Workspace Lifecycle & Concurrency

> **Status:** Phase 2A — Implemented

---

## 1. Workspace Lifecycle States (`WorkspaceState`)
- `CREATING`: Fresh clone directory initialized.
- `IN_USE`: Actively locked and held by a worker job via `AcquiredWorkspace`.
- `READY`: Valid clone persisted in `.quill-workspace.properties` for reuse.
- `FAILED`: Marked when revision resolution or checkout fails mid-lease.
- `CLEANUP_PENDING`: Transitional state prior to deletion.

---

## 2. Concurrency & Locking Strategy
`FileChannelWorkspaceLockProvider` combines:
1. **Intra-JVM `ReentrantLock`** (keyed by `UUID` in `ConcurrentHashMap`) to serialize threads in the same worker JVM.
2. **OS Kernel `FileChannel.lock()`** on `<root>/locks/<repositoryId>.lock` to serialize co-located worker processes sharing the same local disk.
3. **`Semaphore(maxConcurrentOperations)`** to bound total concurrent clones/fetches.

**Limitation:** `FileChannel.lock()` protects threads and co-located OS processes on a shared local filesystem. If multiple worker containers run on separate hosts with isolated ephemeral disks, each container maintains its own local cache; if a shared network filesystem (NFS) were ever introduced, a Redis distributed lock (`SET NX PX`) would be required.

---

## 3. Cleanup & Recovery
- `cleanupWorkspace(repositoryId)` uses non-blocking `tryAcquireLock`: if locked or `IN_USE`, cleanup is skipped safely.
- `cleanupAbandonedWorkspaces(maxIdleDuration)` removes idle workspaces older than the threshold.
- Corrupted or incomplete workspaces (missing `.git/HEAD` or remote URL mismatch) are automatically deleted inside `WorkspacePathGuard` and cleanly re-cloned.
