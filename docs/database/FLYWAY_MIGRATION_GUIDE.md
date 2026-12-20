# Flyway Migration Guide

> **Status:** Phase 1D — Implemented & Verified against PostgreSQL 17.12 (`pgvector`)

---

## 1. Configuration

Flyway (`11.14.1`, managed by Spring Boot `4.0.10`) is configured in `apps/backend/src/main/resources/application.yml`:

- `spring.flyway.enabled=true`
- `spring.flyway.locations=classpath:db/migration`
- `spring.flyway.validate-on-migrate=true`
- `spring.jpa.hibernate.ddl-auto=validate`

Migrations live in `apps/backend/src/main/resources/db/migration/` and run automatically on backend startup before Hibernate validates JPA entities.

---

## 2. Implemented Migration Files (19 MVP Tables)

| Version | File | Tables / Objects Created |
| :--- | :--- | :--- |
| `V1` | `V1__init_extensions_and_auth.sql` | `vector` extension, `users`, `github_installations`, `repositories`, `repository_connections` |
| `V2` | `V2__repository_snapshots_and_code_intelligence.sql` | `repository_versions`, `repository_branches`, `files`, `symbols`, `dependency_edges` |
| `V3` | `V3__hybrid_retrieval_and_embeddings.sql` | `code_chunks` (`'simple'` `TSVECTOR` + GIN), `embedding_models` (single-active partial index), `code_embeddings` (partial HNSW 1536-dim index) |
| `V4` | `V4__webhooks_pr_revisions_and_jobs.sql` | `webhook_deliveries`, `pull_requests`, `pull_request_revisions`, `fk_pull_requests_latest_revision` (`DEFERRABLE INITIALLY DEFERRED`), `pull_request_files`, `analysis_jobs` |
| `V5` | `V5__review_findings_and_evidence.sql` | `review_findings`, `finding_evidence` |

---

## 3. Documented Deviation from Phase 1C.2 Specification

- **`analysis_jobs.fk_analysis_jobs_pr_revision_repo`:** Changed from `ON DELETE SET NULL (pull_request_revision_id)` to `ON DELETE CASCADE`.
  - **Reason:** `V4` enforces `chk_analysis_jobs_pr_revision_required` (`job_type <> 'ANALYZE_PR' OR pull_request_revision_id IS NOT NULL`). Setting `pull_request_revision_id` to `NULL` on revision deletion violated that check constraint in PostgreSQL 17. Using `ON DELETE CASCADE` ensures Stage 2 repository purge cleans `ANALYZE_PR` jobs cleanly.

---

## 4. Rules for Future Migrations

1. Never modify an already-applied `V1`–`V5` migration once merged; add a new `V6__...` migration.
2. Test every new migration against a fresh `pgvector/pgvector:pg17` Testcontainer via `.\mvnw.cmd clean verify`.
