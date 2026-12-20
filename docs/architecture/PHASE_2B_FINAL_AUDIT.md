# Phase 2B Final Architecture and Data Integrity Audit

## 1. Executive Summary

This audit reviewed Phase 2B (File Discovery & Language Detection Engine) across database persistence, `.gitignore` semantics, filesystem security, content hashing, language/category classification, worker test coverage, and 10,000-file scan performance.

Five concrete issues were identified and fixed during the audit, followed by a full 7-module Maven verification (`BUILD SUCCESS`, **53 tests**, **0 failures**, **0 Checkstyle violations**).

---

## 2. Confirmed Protections

- **Version-Scoped File Identity**: `repository_versions` enforces `UNIQUE (repository_id, commit_sha)` and `UNIQUE (id, repository_id)`. `files` enforces `UNIQUE (repository_version_id, file_path)` and `UNIQUE (id, repository_version_id)`, preventing cross-repository or cross-version collisions.
- **Concurrent Version Resolution**: `WorkerFileInventoryRepository.resolveOrCreateRepositoryVersion` and `CodeIntelligenceJdbcRepository.resolveOrCreateRepositoryVersion` use `INSERT ... ON CONFLICT (repository_id, commit_sha) DO NOTHING` followed by `SELECT id`.
- **Idempotent Re-Indexing**: `ON CONFLICT (repository_version_id, file_path) DO UPDATE ... WHERE ... IS DISTINCT FROM ...` preserves existing `files.id` UUIDs for unchanged files, protecting downstream `symbols` and `code_chunks` foreign keys.
- **Transactional Job Linkage**: `FileDiscoveryService.discoverAndPersist` runs inside `@Transactional`, persisting `repository_versions`, `files`, and `analysis_jobs.repository_version_id` atomically while holding an active `PrWorkspaceLease`.
- **Workspace Confinement & Symlink Protection**: `RepositoryFileScanner` walks with `EnumSet.noneOf(FileVisitOption.class)` (never following symlinks), validates every directory and file with `WorkspacePathGuard.assertStrictlyInsideRoot`, prunes `.git` internals, and overrides `visitFileFailed` so unreadable entries become `SKIPPED_UNREADABLE` rather than aborting traversal.
- **No Code Execution**: Discovered repository files are never executed; only metadata and streaming bytes are inspected.

---

## 3. Confirmed Issues & Corrections Made

| # | Area | Confirmed Issue | Correction Applied |
|---|---|---|---|
| 1 | **Re-indexing / Deleted Files** | `WorkerFileInventoryRepository.upsertDiscoveredFiles` upserted current `indexableFiles` but left stale `files` rows behind if a `repository_version_id` was re-indexed with fewer files. | Added `DELETE FROM files WHERE repository_version_id = ? AND NOT (file_path = ANY(?))` (or full version delete when `indexableFiles.isEmpty()`) inside the same `@Transactional` method. |
| 2 | **`.gitignore` Nesting** | `FileExclusionPolicy` only loaded the repository-root `.gitignore`; nested `.gitignore` files in subdirectories were ignored. | Added `FileExclusionPolicy.registerDirectory(relDir, dir)` invoked from `RepositoryFileScanner.preVisitDirectory`, evaluating `.gitignore` nodes from deepest ancestor directory up to root. |
| 3 | **`.gitignore` Case Sensitivity** | `FileExclusionPolicy` passed lowercased paths (`lowerPath`) to JGit `IgnoreNode.isIgnored(...)`, breaking case-sensitive patterns (e.g., `*.CASE` or `README.txt`). | Passed original-case `relativePath` (and directory-relative `subPath` for nested `.gitignore` files) to `IgnoreNode.isIgnored(...)`. |
| 4 | **TOCTOU Symlink & Size Race** | `FileContentHasher.hashFile` opened `Files.newInputStream(file)` without `LinkOption.NOFOLLOW_LINKS` and did not enforce `maxFileSizeBytes` or detect mid-scan size changes. | Switched to `Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)`, added streaming `maxFileSizeBytes` cutoff in `FileContentHasher.hashFile(Path, long)`, and flagged `stats.bytesRead() != size` in `RepositoryFileScanner` as `SKIPPED_UNREADABLE`. |
| 5 | **Over-Broad Test Classification** | `FileLanguageDetector.isTestPath` used `lowerName.endsWith("it." + ext)`, misclassifying production classes such as `Audit.java`, `Commit.java`, and `Unit.java` as `TEST_CODE`. | Changed integration-test suffix matching to case-sensitive `originalName.endsWith("IT." + ext)`. |

---

## 4. Database Correctness Assessment

- **Schema Fit**: The existing V2 `repository_versions` and `files` tables cleanly support Phase 2B without requiring any Flyway migration.
- **Rollback & Atomicity**: `FileDiscoveryService.discoverAndPersist` wraps version resolution, batch file upsert/stale-cleanup, and `analysis_jobs.repository_version_id` update in a single Spring `@Transactional` boundary.
- **`repository_versions.index_status`**: `resolveOrCreateRepositoryVersion` initializes `index_status = 'INDEXING'`. This intentionally remains `'INDEXING'` in Phase 2B until Phase 2C/2D completes symbol extraction and chunk indexing.

---

## 5. `.gitignore` Semantics & Remaining Limitations

Verified via [GitIgnoreSemanticsTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/discovery/GitIgnoreSemanticsTest.java):
- Wildcards (`*.log`, `temp-*.txt`, `**/*.tmp`)
- Negation (`!important.log`)
- Nested `.gitignore` files (`module/.gitignore` with `*.local` and `!keep.local`)
- Directory-specific exclusions (`logs/`)
- Explicit re-inclusion (`dir/*` + `!dir/keep.txt`)
- Root-anchored (`/root-only.txt`) vs nested (`a/**/b.txt`) patterns
- Comments (`#`), blank lines, and case-sensitive patterns (`*.CASE`)

**Remaining Differences vs. Native Git**:
1. Quill does not read `~/.gitignore` (user global excludes) or `.git/info/exclude`.
2. When a directory itself is ignored (e.g., `logs/`), `RepositoryFileScanner` prunes the subtree (`SKIP_SUBTREE`), matching Git's behavior that files inside an ignored directory cannot be re-included unless the directory itself is negated (`!logs/`).
3. `FileContentHasher` checks the first `8 KiB` chunk for NUL (`0x00`) bytes for binary detection; a text header followed by NUL bytes past `8 KiB` would not be flagged as binary by content alone (though known binary extensions are excluded beforehand).

---

## 6. Test Coverage Assessment

Added focused tests in:
- [GitIgnoreSemanticsTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/discovery/GitIgnoreSemanticsTest.java)
- [FileLanguageDetectorTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/discovery/FileLanguageDetectorTest.java) (`Audit.java`, `Commit.java`, `Unit.java` vs `WorkerExecutionIT.java`)
- [RepositoryFileScannerTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/discovery/RepositoryFileScannerTest.java) (Unicode paths `src/日本語/Café.java` and streaming `maxFileSizeBytes` enforcement)
- [WorkerExecutionIT.java](file:///C:/Users/rehan/Quill/apps/workers/src/test/java/dev/quill/workers/execution/WorkerExecutionIT.java) (stale/deleted file cleanup on same-version re-index while preserving `files.id`, alongside existing duplicate Redis notification, lease recovery, and retry-exhaustion ITs)

---

## 7. Performance Benchmark Results

Executed locally against compiled `quill-code-indexer` classes (`DiscoveryBenchmark.java`) on a temporary 10,000-file Java tree:
- **Files Scanned**: `10,000` (`10,000` indexable)
- **Total Bytes Scanned**: `750,000` bytes
- **Total Scan Duration** (walk + path guard + exclusion + language detection + streaming SHA-256 + lexicographical sort): `4,142 ms`
- **Hashing-Only Duration** (10,000 streaming SHA-256 + line-count passes): `867 ms`
- **Approximate Heap Delta**: `11,576 KiB` (~11.3 MiB for holding 10,000 `DiscoveredFile` records in `RepositoryInventory`)
- **Database Batching**: `WorkerFileInventoryRepository` batches JDBC upserts in chunks of `500` rows (20 round trips for 10,000 files); persistence was verified end-to-end in `WorkerExecutionIT` against Testcontainers PostgreSQL 17 and not separately microbenchmarked at 10,000 rows.

---

## 8. Final Maven Validation

Executed after all code and test edits:

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-26.0.2.1"; .\mvnw.cmd clean verify -T 1C
```

| Module | Tests Run | Failures / Errors / Skipped | Checkstyle Violations |
|---|---|---|---|
| `quill-parent` | — | — | 0 |
| `quill-code-indexer` | 17 | 0 / 0 / 0 | 0 |
| `quill-dependency-graph` | 3 | 0 / 0 / 0 | 0 |
| `quill-hybrid-retrieval` | 2 | 0 / 0 / 0 | 0 |
| `quill-review-engine` | 2 | 0 / 0 / 0 | 0 |
| `quill-backend` | 22 (7 unit, 15 IT) | 0 / 0 / 0 | 0 |
| `quill-workers` | 7 (IT) | 0 / 0 / 0 | 0 |
| **Total** | **53** | **0 / 0 / 0** | **0** |

**Status**: `BUILD SUCCESS` (56.879 s wall clock). Ready for human approval before Phase 2C.
