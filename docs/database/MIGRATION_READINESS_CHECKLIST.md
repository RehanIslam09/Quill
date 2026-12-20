# Migration Readiness Checklist (Phase 1C.2)

> **Status:** Ready for Phase 1D Review (No migrations or JPA entities created yet)

---

## 1. PostgreSQL 17 & `pgvector` Compatibility
- [x] **PostgreSQL 17.12 (`pgvector/pgvector:pg17`):** Supports `ON DELETE SET NULL (column_list)` (introduced in PG 15) for nullable composite FKs.
- [x] **`pgvector` Extension:** Enabled via `CREATE EXTENSION IF NOT EXISTS vector;`.
- [x] **Partial HNSW Expression Indexes:** Supported on unconstrained `VECTOR` columns via `((embedding::vector(1536)) vector_cosine_ops) WHERE status = 'INDEXED' AND embedding_dimension = 1536`.

---

## 2. Flyway Migration Ordering (Recommended Sequence)
1. `V1__init_extensions_and_auth.sql`: `pgvector` check, `users`, `github_installations`, `repositories`, `repository_connections`.
2. `V2__repository_snapshots_and_code_intelligence.sql`: `repository_versions`, `repository_branches`, `files`, `symbols`, `dependency_edges`.
3. `V3__hybrid_retrieval_and_embeddings.sql`: `code_chunks` (with `'simple'` `TSVECTOR` + GIN), `embedding_models` (with single-active partial unique index), `code_embeddings` (with partial HNSW expression index).
4. `V4__webhooks_pr_revisions_and_jobs.sql`: `webhook_deliveries`, `pull_requests` (without `latest_revision_id` FK), `pull_request_revisions`, `ALTER TABLE pull_requests ADD CONSTRAINT fk_pr_latest_revision ... DEFERRABLE INITIALLY DEFERRED`, `pull_request_files`, `analysis_jobs`.
5. `V5__review_findings_and_evidence.sql`: `review_findings`, `finding_evidence`.

---

## 3. Foreign Keys, Composite Uniques & Deletion Rules
- [x] `repository_versions`: `UNIQUE (id, repository_id)` → enforced by `repository_branches`, `analysis_jobs`, `review_findings`, `finding_evidence`.
- [x] `files`, `symbols`, `code_chunks`: `UNIQUE (id, repository_version_id)` → enforced by `symbols`, `dependency_edges`, `code_chunks`, `code_embeddings`, `review_findings`, `finding_evidence`.
- [x] `pull_requests`: `UNIQUE (id, repository_id)` → enforced by `pull_request_revisions`.
- [x] `pull_request_revisions`: `UNIQUE (id, pull_request_id)` & `UNIQUE (id, repository_id)` → enforced by `pull_requests.latest_revision_id` (`DEFERRABLE`), `analysis_jobs`, `review_findings`.
- [x] `analysis_jobs`: `UNIQUE (id, pull_request_revision_id)` → enforced by `review_findings`.
- [x] `embedding_models`: `UNIQUE (id, dimension)` → enforced by `code_embeddings`.
- [x] **Deletion Safety:** `repositories.installation_id` is `ON DELETE RESTRICT`; `review_findings`/`finding_evidence` version FKs are `ON DELETE RESTRICT` paired with two-stage repository purge.

---

## 4. State Transitions, Indexes & Locking Semantics
- [x] `webhook_deliveries`: `RECEIVED` → `ENQUEUED` | `DUPLICATE` | `IGNORED` | `FAILED`.
- [x] `analysis_jobs`: `PENDING` → `RUNNING` → `COMPLETED` | `FAILED` | `CANCELLED`; `FOR UPDATE SKIP LOCKED` claim query + `lease_expires_at` recovery + `enqueued_at IS NULL` sweeper.
- [x] `embedding_models`: `BUILDING` → `ACTIVE` → `RETIRED`; `uq_embedding_models_single_active` guarantees at most 1 `ACTIVE` row.
- [x] **Indexes:** GIN on `code_chunks.search_vector`, partial HNSW on `code_embeddings`, covering reverse-traversal index on `dependency_edges`, partial unique `idempotency_key` on `analysis_jobs`.

---

## 5. JPA Mapping Compatibility & Application-Enforced Constraints
- [x] **JPA Composite FKs & `VECTOR` Column:** Verified in Phase 1D: core aggregates (`users`, `github_installations`, `repositories`, `repository_connections`, `pull_requests`, `pull_request_revisions`, `analysis_jobs`) use JPA with scalar UUID FK columns and pass `spring.jpa.hibernate.ddl-auto=validate`; bulk code-intelligence and `pgvector` tables use `JdbcTemplate`.
- [x] **Phase 1D Schema Deviation Logged:** `analysis_jobs.fk_analysis_jobs_pr_revision_repo` was changed from `ON DELETE SET NULL (pull_request_revision_id)` to `ON DELETE CASCADE` because `chk_analysis_jobs_pr_revision_required` forbids `pull_request_revision_id IS NULL` on `ANALYZE_PR` jobs during PR revision purge.
- [ ] **Constraints Enforced in Application Logic (Not PostgreSQL):**
  1. Verifying a user's live GitHub OAuth permission on a repo before inserting `repository_connections` (and refreshing `verified_at`).
  2. Checking `repositories.status = 'ACTIVE'` and `github_installations.status = 'ACTIVE'` before minting GitHub tokens or publishing PR comments.
  3. Ensuring `code_chunks.search_document` is populated with `camelCase`/`snake_case`/package-split tokens before insert.
  4. Ensuring two-stage repository deletion executes Stage 2 purge in dependency order (`finding_evidence` → `review_findings` → `pull_request_revisions` → `repositories`).
