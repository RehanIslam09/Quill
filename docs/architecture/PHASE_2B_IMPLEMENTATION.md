# Phase 2B Implementation Summary

## 1. Scope Implemented

Phase 2B delivers the File Discovery & Language Detection Engine on top of Phase 2A's workspace management and lease isolation:

- **`engines/code-indexer` (`dev.quill.engine.indexer.discovery`)**:
  - `FileLanguage`, `FileCategory`, `ExclusionReason`, `IndexabilityStatus`
  - `DiscoveredFile`, `RepositoryInventory`
  - `FileLanguageDetector`
  - `FileExclusionConfig`, `FileExclusionPolicy`
  - `FileContentHasher`
  - `RepositoryFileScanner`
- **`apps/backend` (`dev.quill.backend.persistence.jdbc`)**:
  - `CodeIntelligenceJdbcRepository` extended with `resolveOrCreateRepositoryVersion` and `upsertFilesIdempotently`.
- **`apps/workers`**:
  - `WorkerFileInventoryRepository` (`dev.quill.workers.persistence`)
  - `FileDiscoveryResult`, `FileDiscoveryService` (`dev.quill.workers.discovery`)
  - `WorkspaceConfiguration` (`repositoryFileScanner` bean)
  - `AnalyzePrPlaceholderHandler` updated to acquire `PrWorkspaceLease` and run `FileDiscoveryService.discoverAndPersist(job.id(), lease)` within the lease lifecycle.
  - `application.yml` updated with `quill.discovery.max-file-size-bytes` and `quill.discovery.respect-gitignore`.

## 2. Database Integration

- Uses the existing V2 tables `repository_versions` and `files` with zero schema changes.
- Enforces `UNIQUE (repository_id, commit_sha)` on `repository_versions` and `UNIQUE (repository_version_id, file_path)` on `files`.
- Idempotent upsert preserves `files.id` for unchanged files (`content_hash`, `language`, `line_count`, `is_test`), protecting future `symbols` and `code_chunks` foreign keys.

## 3. Handoff Contract for Phase 2C

`FileDiscoveryService.discoverAndPersist(UUID jobId, PrWorkspaceLease lease)` returns `FileDiscoveryResult`:

- `repositoryId` (`UUID`)
- `repositoryVersionId` (`UUID`)
- `commitSha` (`String`)
- `inventory` (`RepositoryInventory`)

Phase 2C (AST / Tree-sitter / SCIP Java parsing) will consume `FileDiscoveryResult` while holding the same `PrWorkspaceLease`, reading only `IndexabilityStatus.INDEXABLE` files and mapping parsed symbols to the persisted `files` rows for `repositoryVersionId`.

## 4. Verification

- Unit tests in `engines/code-indexer`: `FileLanguageDetectorTest`, `RepositoryFileScannerTest`.
- End-to-end PostgreSQL + Redis + JGit integration test in `apps/workers`: `WorkerExecutionIT` verifying `repository_versions`, `files`, `analysis_jobs.repository_version_id`, and idempotent re-indexing preserving `files.id`.
- Full Maven build and Checkstyle verification across all 7 modules via `.\mvnw.cmd clean verify`.
