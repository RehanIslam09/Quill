# Database Architecture & Schema Review (Final — Phase 1C.2)

> **Status:** Phase 1C.2 — Migration Readiness Audit (Design Only; No migrations or entities created)

This final review resolves cross-repository referential integrity gaps, circular PR revision FKs, worker lease/heartbeat recovery, atomic embedding model activation, and two-stage deletion conflicts identified in Phase 1C.1.

---

## 1. Phase 1C.2 Integrity Issues Found & Fixed

1. **Cross-Repository FK Leaks:** `repository_branches.latest_version_id`, `analysis_jobs.repository_version_id`, `analysis_jobs.pull_request_revision_id`, `review_findings`, and `finding_evidence` used single-column FKs that could theoretically link records across different `repositories`.
   - **Fix:** Added `UNIQUE (id, repository_id)` on `repository_versions`, `pull_requests`, `pull_request_revisions`, and `review_findings`. Denormalized `repository_id` onto `pull_request_revisions`, `review_findings`, and `finding_evidence`, enforcing composite FKs throughout.
2. **PR Revision vs. Job/Finding Consistency & Circular FK:** `pull_requests.latest_revision_id` ↔ `pull_request_revisions.pull_request_id` is circular, and `review_findings` could reference a different revision than its `analysis_job`.
   - **Fix:** Added `UNIQUE (id, pull_request_id)` on `pull_request_revisions` and `DEFERRABLE INITIALLY DEFERRED` FK on `pull_requests(latest_revision_id, id)`. Added `UNIQUE (id, pull_request_revision_id)` on `analysis_jobs` and composite FK `(analysis_job_id, pull_request_revision_id)` on `review_findings`.
3. **Worker Lease, Heartbeat & Sweeper Bugs:** Phase 1C.1's sweeper had no lease expiration, heartbeat, or retry backoff (`next_attempt_at`), and could re-enqueue already-enqueued `PENDING` jobs.
   - **Fix:** Added `worker_id`, `heartbeat_at`, `lease_expires_at`, and `next_attempt_at` to `analysis_jobs`. Claiming uses `FOR UPDATE SKIP LOCKED` over `(PENDING AND next_attempt_at <= now()) OR (RUNNING AND lease_expires_at < now())`. Sweeper only re-notifies `PENDING` jobs where `enqueued_at IS NULL`.
4. **Non-Atomic `is_active` Flag & Cross-Snapshot Embedding Reuse:** Storing `is_active` on millions of `code_embeddings` rows prevented atomic single-row model cutover.
   - **Fix:** Added **`embedding_models`** (19th table) with a single-active-row partial unique index (`WHERE status = 'ACTIVE'`), composite FK `(embedding_model_id, embedding_dimension)` to `code_embeddings`, and SQL content-hash copy-forward across snapshots.
5. **Cascade vs. `ON DELETE RESTRICT` Conflict:** Deleting `repositories` (`ON DELETE CASCADE`) would fail if `review_findings` / `finding_evidence` held `ON DELETE RESTRICT` on `repository_versions`.
   - **Fix:** Two-stage deletion (`marked_for_deletion_at` on `repositories`): purge expired findings/revisions first, then cascade-delete the repository.

---

## 2. Final MVP Scope Summary (19 Tables)

- **Users & GitHub Integration (4):** `users`, `github_installations`, `repositories`, `repository_connections`
- **Code Intelligence & Hybrid Retrieval (8):** `repository_branches`, `repository_versions`, `files`, `symbols`, `dependency_edges`, `code_chunks`, `embedding_models`, `code_embeddings`
- **PR Analysis & Grounded Evidence (7):** `webhook_deliveries`, `pull_requests`, `pull_request_revisions`, `pull_request_files`, `analysis_jobs`, `review_findings`, `finding_evidence`

**Deferred:** `symbol_references`, `impact_analysis`, `model_usage` (soon), `analysis_job_attempts`.
