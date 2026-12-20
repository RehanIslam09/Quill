# File Discovery Architecture (Phase 2B)

## 1. Overview

Phase 2B implements Quill's deterministic repository file discovery and inventory persistence layer inside `engines/code-indexer` (`dev.quill.engine.indexer.discovery`) and `apps/workers` (`dev.quill.workers.discovery` and `dev.quill.workers.persistence`).

It builds directly on Phase 2A's `RepositoryIngestionService`, `RepositoryWorkspaceManager`, and `PrWorkspaceLease` without introducing a second repository acquisition mechanism or modifying the 19-table PostgreSQL schema.

## 2. End-to-End Flow

```mermaid
sequenceDiagram
    participant Worker as AnalyzePrPlaceholderHandler
    participant Ingest as RepositoryIngestionService
    participant Lease as PrWorkspaceLease
    participant Discovery as FileDiscoveryService
    participant Scanner as RepositoryFileScanner
    participant DB as WorkerFileInventoryRepository

    Worker->>Ingest: ingestForPullRequest(request)
    Ingest-->>Worker: PrWorkspaceLease (holds workspace lock)
    Worker->>Discovery: discoverAndPersist(jobId, lease)
    Discovery->>Scanner: scan(headWorkspaceRoot, commitSha)
    Scanner->>Scanner: Walk tree (NOFOLLOW_LINKS, depth-first deterministic sort)
    Scanner->>Scanner: Apply FileExclusionPolicy (.git, .gitignore, defaults, user rules)
    Scanner->>Scanner: Detect language & category (FileLanguageDetector)
    Scanner->>Scanner: Stream SHA-256 + line count + binary check (FileContentHasher)
    Scanner-->>Discovery: RepositoryInventory
    Discovery->>DB: resolveOrCreateRepositoryVersion(repoId, headSha)
    Discovery->>DB: upsertDiscoveredFiles(versionId, indexableFiles)
    Discovery->>DB: linkJobRepositoryVersion(jobId, versionId)
    Discovery-->>Worker: FileDiscoveryResult
    Worker->>Lease: close() (releases workspace lock)
```

## 3. Core Abstractions (`engines/code-indexer`)

| Type | Responsibility |
|---|---|
| `RepositoryFileScanner` | Deterministic filesystem walker rooted at a checked-out workspace directory. Enforces workspace boundary checks, symlink safety, exclusion evaluation, language detection, and streaming content hashing. |
| `RepositoryInventory` | Immutable snapshot summary containing `commitSha`, ordered `List<DiscoveredFile>`, and aggregate counts (`totalFiles`, `indexableFiles`, `excludedFiles`, `unreadableFiles`). |
| `DiscoveredFile` | Immutable per-file metadata record: repository-relative path, filename, extension, `FileLanguage`, `FileCategory`, size in bytes, lowercase hex SHA-256 `contentHash`, `lineCount`, `binary`, `generated`, `vendored`, `IndexabilityStatus`, and `ExclusionReason`. |
| `FileLanguageDetector` | Deterministic extension and special-filename classifier mapping paths to `FileLanguage` and `FileCategory`, plus test-file heuristics (`isTestFile`). |
| `FileExclusionPolicy` | Multi-layered exclusion evaluator using `FileExclusionConfig` and JGit `IgnoreNode` for `.gitignore` rules. |
| `FileContentHasher` | Buffered streaming SHA-256 calculator (`8 KiB` buffer) that simultaneously counts lines and detects NUL-byte binary content in a single pass. |

## 4. Security & Determinism Guarantees

1. **Path Normalization & Confinement**:
   - Every walked path is resolved via `toRealPath(LinkOption.NOFOLLOW_LINKS)` and verified to remain inside `workspaceRoot.toRealPath()`.
   - All persisted paths use normalized `/` separators relative to the repository root; absolute machine paths are never persisted.
2. **Symlink Safety**:
   - `Files.walkFileTree` runs without `FOLLOW_LINKS`.
   - Symlinks pointing outside the workspace root or forming cycles are never followed and are recorded with `ExclusionReason.SYMLINK_OUTSIDE_WORKSPACE` if encountered as symbolic links.
3. **Deterministic Ordering**:
   - Entries within each directory are sorted lexicographically by normalized relative path before recursion so `RepositoryInventory` order is identical across operating systems and filesystems.
4. **Bounded Memory**:
   - Files exceeding `maxFileSizeBytes` (default `1 MiB`) are excluded before hashing (`ExclusionReason.OVERSIZED_FILE`).
   - Eligible files are streamed in `8 KiB` chunks; entire files are never loaded into heap memory.
5. **Reader Isolation**:
   - `FileDiscoveryService.discoverAndPersist(UUID jobId, PrWorkspaceLease lease)` executes strictly while the `PrWorkspaceLease` is open, preventing concurrent worker jobs from mutating the checked-out `HEAD`.

## 5. Worker Persistence & Idempotency

- `WorkerFileInventoryRepository` resolves or creates the `repository_versions` row via `INSERT ... ON CONFLICT (repository_id, commit_sha) DO NOTHING` followed by `SELECT`.
- Only `IndexabilityStatus.INDEXABLE` files are persisted to `files` using JDBC batch `INSERT ... ON CONFLICT (repository_version_id, file_path) DO UPDATE ... WHERE ... IS DISTINCT FROM ...`.
- Unchanged rows are not updated, preserving existing `files.id` UUIDs and downstream `symbols` / `code_chunks` foreign keys on re-indexing.
- `analysis_jobs.repository_version_id` is linked to the resolved `repository_version_id` within the same transaction.
