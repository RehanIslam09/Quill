# Scalability & Reliability Architecture

> **Status:** Phase 0 — Architectural Blueprint (Not yet implemented)

Quill processes potentially large repositories and bursty pull request traffic while coordinating external build tools (SCIP Java), databases (`pgvector`), and rate-limited AI providers. This document outlines anticipated bottlenecks and the architectural mitigations planned for each.

---

## 1. Large Repository Ingestion
- **Challenge:** Repositories with 10,000+ Java files can overwhelm memory during full AST parsing, SCIP compilation, and embedding generation.
- **Mitigation:**
  - Use **shallow clones** (`git clone --depth=1`) for baseline indexing and fetch only necessary commit ranges for PRs.
  - Stream file parsing and batch database upserts (e.g., 500 symbols/chunks per transaction) rather than holding entire repository ASTs in JVM heap.
  - Enforce configurable repository size limits (`MAX_REPO_SIZE_MB`) and exclude generated directories (`target/`, `build/`, `node_modules/`).
  - Run `scip-java` in bounded-memory containers with explicit JVM heap caps.

## 2. Incremental Indexing
- **Challenge:** Re-indexing an entire repository on every commit or PR push is prohibitively slow and expensive.
- **Mitigation:**
  - Store SHA-256 content hashes per `files` row and `code_chunks` row.
  - On `synchronize` or `push` events, compute `git diff --name-status <base_sha> <head_sha>` and only re-parse modified/added files.
  - Only re-embed `code_chunks` whose `content_hash` has changed; unchanged chunks reuse existing `code_embeddings`.
  - Prune `symbols`, `symbol_references`, and `dependency_edges` belonging to deleted or modified files before inserting updated records.

## 3. Concurrent Pull Requests
- **Challenge:** Multiple PRs opened or updated simultaneously on the same repository can cause race conditions on shared index state or redundant work.
- **Mitigation:**
  - Version-scope `files`, `symbols`, and `dependency_edges` via `repository_versions` (tied to commit SHA) so concurrent PR analyses do not corrupt the default branch's baseline index.
  - Acquire a Redis distributed lock keyed by `(repository_id, head_sha)` so duplicate webhook deliveries coalesce onto a single job.
  - Debounce rapid `synchronize` pushes (e.g., force-pushes in quick succession) by cancelling superseded `PENDING` jobs for the same PR.

## 4. Queue Backpressure
- **Challenge:** A surge of webhooks (e.g., monorepo release or Dependabot batch) can saturate worker pools and database connections.
- **Mitigation:**
  - Bounded Redis queue depth with per-organization fairness (avoiding one noisy repository starving all others).
  - Separate priority queues: `pr-review` (high priority, latency-sensitive) vs. `repo-full-index` (background priority).
  - Worker concurrency limits (`WORKER_CONCURRENCY`) matched to available CPU/RAM and PostgreSQL connection pool size (HikariCP).

## 5. Rate Limits (GitHub & AI Providers)
- **Challenge:** GitHub App APIs and LLM/embedding APIs enforce strict RPM/TPM (requests/tokens per minute) quotas.
- **Mitigation:**
  - Batch GitHub inline review comments into a single `Create a review` API call per PR rather than one request per finding.
  - Cache GitHub installation tokens (valid for 1 hour) in Redis.
  - Implement token-bucket rate limiters in the AI client layer and respect `Retry-After` headers.

## 6. Embedding Costs
- **Challenge:** Embedding every line of code on every PR is costly and unnecessary.
- **Mitigation:**
  - Content-hash deduplication skips unchanged AST chunks.
  - Exclude boilerplate, generated code, and test fixtures where configured.
  - Track per-repository and per-job token consumption in `model_usage` to enforce configurable budgets (`AI_MAX_TOKENS_PER_REVIEW`).

## 7. Caching Strategy
- **Redis Caches:**
  - GitHub App installation tokens.
  - Frequently accessed PR dashboard summaries and serialized blast-radius subgraphs (invalidated on new `head_sha`).
  - Optional embedding cache keyed by `(embedding_model, content_hash)`.

## 8. Retry Handling & Dead-Letter Queues
- **Transient Failures** (network timeouts, HTTP 429/503 from GitHub or AI providers): Exponential backoff with jitter (e.g., 3 retries).
- **Permanent Failures** (corrupt repo, invalid config, exceeded max repo size): Move job to a Dead-Letter Queue (DLQ), mark `review_jobs.status = FAILED` with structured error metadata, and avoid infinite retry loops.

## 9. Model Provider Failures
- **Challenge:** Primary LLM provider outages or degraded latency should not silently drop PR reviews.
- **Mitigation:**
  - Provider-independent `ReasoningModelClient` abstraction supports configuring a fallback model/provider (`AI_MODEL_FALLBACK`).
  - Circuit breaker around AI provider calls; if both primary and fallback fail, Quill can still publish **deterministic guardrail findings** and **blast-radius impact** with a clear notice that AI reasoning was unavailable.
