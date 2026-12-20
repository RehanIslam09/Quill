# Worker Operations Guide

> **Status:** Phase 1E — Worker Execution Foundation

---

## 1. Worker Lifecycle (`apps/workers`)

- **Redis Notification Consumer:** `WorkerLifecycleService` pops job IDs from `quill:jobs:notify` (`QUILL_JOBS_QUEUE_KEY`) and drains eligible jobs via `WorkerJobExecutor`.
- **Database Fallback & Lease Recovery:** `WorkerJobRepository.claimNextJob` uses `FOR UPDATE SKIP LOCKED` to claim `(status = 'PENDING' AND next_attempt_at <= now())` or expired leases `(status = 'RUNNING' AND lease_expires_at < now())`.
- **Heartbeats:** While executing, `WorkerJobExecutor` periodically renews `heartbeat_at` and `lease_expires_at` (`WORKER_LEASE_DURATION_SECONDS`).
- **Retry Backoff & Terminal Failure:** Failures compute exponential backoff (`5s * 2^attempt`) into `next_attempt_at`; exhausting `max_attempts` transitions the job to terminal `FAILED`.
- **Unenqueued Job Sweeper:** Periodically queries `status = 'PENDING' AND enqueued_at IS NULL` and re-pushes missed job IDs to Redis.
- **Graceful Shutdown:** `SmartLifecycle.stop()` stops new claims and waits for in-flight execution to finish.

---

## 2. Phase 1E Placeholder Behavior

`AnalyzePrPlaceholderHandler` is a **temporary Phase 1E placeholder** that verifies `pull_request_revisions` existence and completes `ANALYZE_PR` jobs without running Tree-sitter/SCIP indexing, LLM reasoning, or inventing findings.

---

## 3. Key Metrics & Logs

- `quill.webhook.received`, `quill.webhook.signature.rejected`, `quill.webhook.duplicate`, `quill.webhook.unsupported`
- `quill.pr.revision.created`, `quill.pr.revision.reused`
- `quill.job.created`, `quill.job.redis_notify_failed`, `quill.job.claimed`, `quill.job.completed`, `quill.job.retried`, `quill.job.failed`, `quill.job.lease_recovered`
