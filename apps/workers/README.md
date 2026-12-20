# Quill Workers (`apps/workers`)

> **Status:** Phase 0 — Foundation & Architecture (Not yet implemented)

## Responsibility

Asynchronous background workers execute long-running, compute-intensive pipelines off the API request path. They will be responsible for:

- Pulling jobs from the Redis-backed queue with backpressure and retry handling.
- Executing repository cloning/checkout in sandboxed environments.
- Orchestrating the `code-indexer`, `dependency-graph`, `hybrid-retrieval`, and `review-engine` modules.
- Publishing completed PR reviews and status checks back to GitHub.

## Related Documentation

- [System Overview](../../docs/architecture/SYSTEM_OVERVIEW.md)
- [Scalability](../../docs/architecture/SCALABILITY.md)
- [Engine Boundaries](../../docs/architecture/ENGINE_BOUNDARIES.md)
