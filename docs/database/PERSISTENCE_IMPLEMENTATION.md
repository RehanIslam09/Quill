# Persistence Layer Implementation

> **Status:** Phase 1D — Implemented & Verified

---

## 1. Hybrid JPA + JDBC Architecture

Quill splits persistence between **Spring Data JPA** (for core domain aggregates) and **`JdbcTemplate`** (for bulk code intelligence, worker leases, and `pgvector` similarity queries) under `apps/backend/src/main/java/dev/quill/backend/persistence/`:

- **`jpa/entity/` & `jpa/repository/`:**
  - `UserEntity` / `UserJpaRepository` (`users`)
  - `GitHubInstallationEntity` / `GitHubInstallationJpaRepository` (`github_installations`)
  - `RepositoryEntity` / `RepositoryJpaRepository` (`repositories`)
  - `RepositoryConnectionEntity` / `RepositoryConnectionJpaRepository` (`repository_connections`)
  - `PullRequestEntity` / `PullRequestJpaRepository` (`pull_requests`)
  - `PullRequestRevisionEntity` / `PullRequestRevisionJpaRepository` (`pull_request_revisions`)
  - `AnalysisJobEntity` / `AnalysisJobJpaRepository` (`analysis_jobs`)
  - *Design note:* Entities map scalar `UUID` foreign keys instead of complex composite `@ManyToOne` graphs, preventing N+1 loading and circular JPA references while passing `spring.jpa.hibernate.ddl-auto=validate`.

- **`jdbc/`:**
  - `AnalysisJobJdbcRepository`: Atomic `FOR UPDATE SKIP LOCKED` job claiming (`PENDING` and expired `RUNNING` leases), `renewLease`, `markCompleted`, `recordFailure` (exponential backoff + terminal `FAILED`), `markEnqueued`, and `findUnenqueuedPendingJobIds`.
  - `EmbeddingJdbcRepository`: `registerModel`, atomic `activateModel` (`RETIRED` → `ACTIVE`), `findActiveModel`, `markChunkIndexed`, `markChunkFailed`, `copyForwardByContentHash`, and `searchSimilar` (`<=>` cosine distance).
  - `CodeIntelligenceJdbcRepository`: `createRepositoryVersion` and 500-row JDBC batch inserts for `files`, `symbols`, `dependency_edges`, and `code_chunks`.
