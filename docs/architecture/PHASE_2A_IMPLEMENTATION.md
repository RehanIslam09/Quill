# Phase 2A Implementation Summary

> **Status:** Phase 2A — Complete

---

## 1. Failure Classification & Retry Policy (`RepositoryIngestionException`)

| `FailureKind` | Retryable? | Worker Behavior |
| :--- | :--- | :--- |
| `INVALID_REMOTE_URL` | No | `recordPermanentFailure` → terminal `FAILED` |
| `PATH_SECURITY_VIOLATION` | No | `recordPermanentFailure` → terminal `FAILED` |
| `AUTHENTICATION_FAILED` | No | `recordPermanentFailure` → terminal `FAILED` |
| `REVISION_NOT_FOUND` | No | `recordPermanentFailure` → terminal `FAILED` |
| `CORRUPTED_WORKSPACE` | Yes | Auto-recloned in `acquireWorkspace`, or retried with backoff |
| `TRANSIENT_NETWORK_ERROR` | Yes | Exponential retry backoff (`next_attempt_at`) |
| `LOCK_TIMEOUT` / `IO_ERROR` | Yes | Exponential retry backoff (`next_attempt_at`) |

---

## 2. Phase 2B Handoff Contract
`AnalyzePrPlaceholderHandler` invokes `RepositoryIngestionService.ingestForPullRequestJob(job)` and produces `RepositoryIngestionResult(repositoryId, pullRequestRevisionId, baseSha, headSha, workspaceReused)`. In **Phase 2B**, `engines/code-indexer` will receive the acquired workspace directory to run Tree-sitter Java parsing, SCIP Java indexing, and `files`/`symbols`/`code_chunks` persistence.
