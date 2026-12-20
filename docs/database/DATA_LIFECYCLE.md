# Data Lifecycle, State Machines & Deletion Strategy (Final — Phase 1C.2)

> **Status:** Phase 1C.2 — Migration Readiness Audit (Design Only; No migrations or implementation yet)

---

## 1. Webhook Delivery & Analysis Job State Machines

### `webhook_deliveries.status`
`RECEIVED` → `ENQUEUED` | `DUPLICATE` | `IGNORED` | `FAILED`
- Duplicate `github_delivery_id` (`ON CONFLICT DO NOTHING`) returns `202 Accepted` without creating a job.
- `FAILED` deliveries retain `event_metadata JSONB`, `processed_at`, and `error_message` for safe replay (`FAILED` → `ENQUEUED`).

### `analysis_jobs.status` (Worker Lease & Recovery)
`PENDING` → `RUNNING` → `COMPLETED` | `FAILED` | `CANCELLED`
- **Atomic Claiming:** Workers claim either `(status = 'PENDING' AND next_attempt_at <= now())` or expired leases `(status = 'RUNNING' AND lease_expires_at < now())` using `FOR UPDATE SKIP LOCKED`, setting `worker_id`, `heartbeat_at = now()`, `lease_expires_at = now() + interval '5 minutes'`, and `attempt_count = attempt_count + 1`.
- **Lease Renewal:** Long-running indexing jobs renew `heartbeat_at = now()` and `lease_expires_at = now() + interval '5 minutes'` periodically.
- **Retry Exhaustion:** If `attempt_count >= max_attempts` on failure or lease expiration, the job transitions to terminal `FAILED`. Otherwise it returns to `PENDING` with exponential backoff on `next_attempt_at`.
- **Unenqueued Sweeper:** Only re-pushes `status = 'PENDING' AND enqueued_at IS NULL AND created_at < now() - interval '15 seconds'` to Redis—never re-enqueuing already-enqueued `PENDING` jobs.
- **Idempotency Keys:** The partial unique index on `idempotency_key` applies only `WHERE status IN ('PENDING', 'RUNNING')`. Once a job reaches `COMPLETED`/`FAILED`, the key is released so manual re-analysis can enqueue a new job.

---

## 2. Atomic Embedding Model Activation & Cross-Snapshot Reuse
- **`embedding_models`:** Only one row may have `status = 'ACTIVE'` (`uq_embedding_models_single_active`).
- **Rollout:** New model (`BUILDING`) populates `code_embeddings` (`PENDING` → `INDEXED` / `FAILED`) while the previous `ACTIVE` model serves live queries uninterrupted.
- **Atomic Cutover:** One transaction sets the old model `RETIRED` and the new model `ACTIVE`.
- **Cross-Snapshot Reuse:** When indexing a new `repository_version_id`, `code_chunks` are inserted for the new version, and `code_embeddings` copies matching vectors in SQL from prior `INDEXED` chunks with the same `content_hash` and `embedding_model_id`—avoiding external API calls.

---

## 3. Two-Stage Repository Deletion (Resolving `RESTRICT` Conflicts)
Because `review_findings` and `finding_evidence` hold `ON DELETE RESTRICT` on `repository_versions` (protecting retained findings from premature evidence loss), `repositories` uses **two-stage deletion**:
1. **Stage 1 (Mark):** Orphaned repositories (zero `repository_connections` past configurable `QUILL_ORPHAN_REPO_RETENTION_DAYS`) are marked `status = 'PENDING_DELETE'` and `marked_for_deletion_at = now()`.
2. **Stage 2 (Purge):** A background cleanup job deletes expired `finding_evidence` → `review_findings` → `pull_request_revisions` (releasing `RESTRICT` locks), then executes `DELETE FROM repositories`, which cleanly cascades `repository_versions`, `files`, `symbols`, `dependency_edges`, `code_chunks`, and `code_embeddings`.

---

## 4. GitHub Authorization & Comment Publication
- **User API Access:** Requires `repository_connections` (`user_id`, `repository_id`, `role IN ('OWNER', 'MAINTAINER', 'VIEWER')`) AND `github_installations.status = 'ACTIVE'` AND `repositories.status = 'ACTIVE'`.
- **Comment Publication (`apps/workers`):** Re-verifies `repositories.status = 'ACTIVE'` and `github_installations.status = 'ACTIVE'` before minting an installation token and posting PR reviews.
