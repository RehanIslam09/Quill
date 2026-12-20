# Engine Boundaries & Component Responsibilities

> **Status:** Phase 0 — Architectural Blueprint (Not yet implemented)

## Architectural Philosophy: Modular Monolith Before Microservices

Quill deliberately separates domain intelligence into distinct modules under `engines/` while running them inside a cohesive backend/worker deployment model. **We do not introduce microservices or inter-service RPC (gRPC/HTTP) between engines at this stage.**

Reasons:
1. All engines share a consistent transactional view of repository state in PostgreSQL.
2. In-process Java interfaces eliminate serialization overhead, distributed tracing complexity, and network failure modes between tightly coupled analysis stages.
3. Strict package and interface boundaries allow any engine (e.g., `code-indexer` or `hybrid-retrieval`) to be extracted into an independent service later if scaling demands it.

---

## Component Boundaries

### 1. Backend (`apps/backend`)
- **Owns:** HTTP/REST API layer, GitHub webhook endpoint, GitHub App authentication, user/workspace authorization, job submission, and read-model DTOs for the frontend.
- **Must NOT:** Execute long-running Git clones, AST parsing, SCIP builds, or LLM calls on HTTP request threads.
- **Communicates with:** PostgreSQL (read/write), Redis (enqueue jobs, read cache), Frontend (JSON REST API).

### 2. Frontend (`apps/frontend`)
- **Owns:** UI state, React Flow graph rendering, PR review presentation, filtering, and client-side caching (TanStack Query / Zustand).
- **Must NOT:** Contain business logic, direct database connections, or direct calls to AI/GitHub APIs.
- **Communicates with:** `apps/backend` via typed REST API contracts.

### 3. Workers (`apps/workers`)
- **Owns:** Job queue consumption, distributed locking, sandboxed workspace lifecycle (clone, cleanup), pipeline orchestration, retries, and GitHub review publication.
- **Must NOT:** Expose public HTTP APIs or bypass engine interfaces to write raw analysis logic.
- **Communicates with:** Redis (job queue), `engines/*` (in-process Java interfaces), PostgreSQL (job state), GitHub API (clone & publish).

### 4. Code Indexer (`engines/code-indexer`)
- **Owns:** Language-specific syntactic parsing (Tree-sitter Java), semantic indexing (SCIP Java integration), symbol normalization, and incremental file-diff detection.
- **Must NOT:** Perform graph traversal algorithms, vector similarity search, or LLM prompting.
- **Inputs:** Sandboxed repository path + target commit SHA + optional changed-file list.
- **Outputs:** Normalized `IndexedFile`, `Symbol`, and `SymbolReference` domain objects.

### 5. Dependency Graph Engine (`engines/dependency-graph`)
- **Owns:** Graph model construction (`Node`, `DependencyEdge`), persistence to PostgreSQL graph tables, reverse-dependency traversal, cycle detection, and blast-radius calculation.
- **Must NOT:** Parse raw source code or call embedding/LLM APIs.
- **Inputs:** `Symbol` / `SymbolReference` sets or a list of changed `symbolId`s.
- **Outputs:** `BlastRadiusResult` (impacted nodes, traversal paths, affected test targets).

### 6. Hybrid Retrieval Engine (`engines/hybrid-retrieval`)
- **Owns:** AST-aware code chunking, embedding provider abstraction, `pgvector` similarity search, full-text search, graph-expanded retrieval, Reciprocal Rank Fusion (RRF), and token-budget packing.
- **Must NOT:** Construct the dependency graph or generate PR review judgments.
- **Inputs:** `Symbol` ASTs for indexing; query descriptors (changed symbols + blast-radius IDs + token budget) for retrieval.
- **Outputs:** Ranked `CodeChunk` context bundle within the requested token limit.

### 7. Review Engine (`engines/review-engine`)
- **Owns:** Git diff parsing, diff-hunk-to-symbol mapping, deterministic static/architectural guardrails, AI reasoning prompt construction, structured output parsing, evidence validation, severity classification, and test recommendations.
- **Must NOT:** Manage Redis queues, GitHub webhook signatures, or raw database migrations.
- **Inputs:** PR diff + repository context + `DependencyGraph` & `HybridRetrieval` interfaces.
- **Outputs:** Validated `ReviewFinding` list, `ImpactAnalysis` summary, and `ModelUsage` telemetry.

---

## Dependency Direction Rule

```mermaid
flowchart TD
    BE["apps/backend"] --> PG["PostgreSQL / Redis"]
    WK["apps/workers"] --> RE["engines/review-engine"]
    WK --> CI["engines/code-indexer"]
    WK --> DG["engines/dependency-graph"]
    WK --> HR["engines/hybrid-retrieval"]
    RE --> DG
    RE --> HR
    HR --> DG
```

- `apps/*` may depend on `engines/*`.
- `engines/review-engine` may depend on `engines/dependency-graph` and `engines/hybrid-retrieval` via clean interfaces.
- `engines/code-indexer` has **zero** dependencies on `review-engine` or `hybrid-retrieval`.
- No engine may depend on `apps/backend` or `apps/workers`.
