# Webhook Processing Architecture

> **Status:** Phase 1E — Implemented

---

## 1. Ingestion & Security Flow

1. `GitHubWebhookController` reads raw request bytes (`byte[]`) and checks `X-GitHub-Delivery` and `X-GitHub-Event` (`400 Bad Request` if missing).
2. `GitHubWebhookSignatureVerifier` computes HMAC-SHA256 over the raw bytes using `GITHUB_WEBHOOK_SECRET` and compares via `MessageDigest.isEqual` (`401 Unauthorized` on mismatch or missing secret).
3. Raw payloads and secrets are **never** logged or persisted; only SHA-256 `payload_hash` and sanitized routing metadata (`event_metadata JSONB`) are stored in `webhook_deliveries`.

---

## 2. Supported Events & Validation

- **Supported:** `pull_request` with `action` in `{opened, synchronize, reopened, edited, closed}`.
- **Unsupported:** Persisted in `webhook_deliveries` with `status = 'IGNORED'` and acknowledged with `202 Accepted`.
- **Installation & Repository Validation:** Events are accepted only when matching `ACTIVE` rows exist in `github_installations` and `repositories` with matching `installation_id`.

---

## 3. Idempotency, PR Revisions & Out-of-Order Protection

- **Delivery Idempotency:** `INSERT INTO webhook_deliveries ... ON CONFLICT (github_delivery_id) DO NOTHING`. Duplicate deliveries return `202 Accepted` (`DUPLICATE`) without modifying original delivery metadata or creating jobs.
- **PR Revisions:** Resolved/created in `pull_request_revisions` keyed by `(pull_request_id, base_sha, head_sha)`.
- **Out-of-Order Protection:** Compares `pull_request.updated_at` against `pull_requests.updated_at`; older events never regress `title`, `state`, or `latest_revision_id`.
- **Superseded Job Cancellation:** New revisions or `closed` events cancel superseded `PENDING` jobs (`CANCELLED`), never interrupting `RUNNING` jobs.
- **Durable Job + After-Commit Redis:** `analysis_jobs` is committed atomically in the same transaction; `RedisJobNotifier` pushes `jobId` to `quill:jobs:notify` in `TransactionSynchronization.afterCommit()` and stamps `enqueued_at`. Redis failures leave the `PENDING` job intact for the worker sweeper.
