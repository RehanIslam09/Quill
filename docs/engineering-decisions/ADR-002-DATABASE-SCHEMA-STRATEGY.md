# ADR-002: Database Schema & Multi-Tenancy Strategy (Final — Phase 1C.2)

- **Status:** Proposed (Phase 1C.2 — Ready for Human Approval & Phase 1D Flyway Implementation)
- **Date:** 2026-12-15
- **Context:** Phase 1C.2 finalized the 19-table PostgreSQL 17 + `pgvector` schema for Flyway and JPA readiness.

---

## Key Decisions

1. **Full Cross-Repository & Cross-Version Composite FKs:** Enforce `UNIQUE (id, repository_id)` and `UNIQUE (id, repository_version_id)` across parent tables with composite FKs (including `DEFERRABLE INITIALLY DEFERRED` on `pull_requests.latest_revision_id` and PostgreSQL 15+ `ON DELETE SET NULL (col)`).
2. **Lease-Based Durable Job Queue (`analysis_jobs`):** `worker_id`, `heartbeat_at`, `lease_expires_at`, and `next_attempt_at` with `FOR UPDATE SKIP LOCKED` claiming and an `enqueued_at IS NULL` sweeper—eliminating dual-write job loss and crash-hung `RUNNING` jobs without Kafka.
3. **Central `embedding_models` Registry:** Single-active-model partial unique index (`WHERE status = 'ACTIVE'`), composite `(embedding_model_id, embedding_dimension)` FK, and SQL content-hash copy-forward across snapshots.
4. **Two-Stage Repository Deletion:** Mark orphaned repositories (`marked_for_deletion_at`), purge expired findings/revisions first to release `ON DELETE RESTRICT` locks on `repository_versions`, then cascade-delete the repository.
5. **`'simple'` FTS + Code-Aware Tokenization:** `to_tsvector('simple', search_document)` avoids English stemming/stop-word corruption of identifiers.
6. **Application-Layer Authorization (RLS Deferred):** Enforce `repository_connections` + `github_installations.status = 'ACTIVE'` + `repositories.status = 'ACTIVE'` in application/repository queries.
