# End-to-End Data Flow

> **Status:** Phase 0 — Architectural Blueprint (Not yet implemented)

This document traces the complete data transformation pipeline from an external GitHub pull request event through Quill's intelligence engines to final publication on GitHub and visualization in the dashboard.

## Pipeline Overview

```mermaid
flowchart LR
    A["1. GitHub Webhook"] --> B["2. Spring Boot Backend"]
    B --> C["3. Redis Job Queue"]
    C --> D["4. Repository Checkout and Incremental Indexing"]
    D --> E["5. AST and Semantic Analysis"]
    E --> F["6. Dependency Graph Construction"]
    F --> G["7. Vector Embedding"]
    G --> H["8. Hybrid Retrieval"]
    H --> I["9. Deterministic Analysis"]
    I --> J["10. AI Review and Validation"]
    J --> K["11. GitHub Review Publication"]
    J --> L["12. Dashboard Visualization"]
```

---

## Stage-by-Stage Data Transformations

### 1. GitHub Webhook → 2. Spring Boot Backend
- **Input:** HTTP `POST` from GitHub (`pull_request` event: `opened`, `synchronize`, `reopened`) with `X-Hub-Signature-256` and `X-GitHub-Delivery` headers.
- **Processing:**
  - Verify HMAC signature using `GITHUB_WEBHOOK_SECRET`.
  - Check idempotency key (`X-GitHub-Delivery`) to discard duplicate deliveries.
  - Persist `pull_requests`, `pull_request_files`, and `review_jobs` (`status = PENDING`) in PostgreSQL.
- **Output:** `202 Accepted` HTTP response to GitHub; job payload pushed to Redis.

### 3. Job Queue → 4. Repository Checkout & Incremental Indexing
- **Input:** `ReviewJobMessage` (`repositoryId`, `pullRequestId`, `baseSha`, `headSha`).
- **Processing:**
  - Worker acquires a distributed lock (Redis) per `(repositoryId, headSha)` to prevent duplicate concurrent work.
  - Checks out `headSha` in an ephemeral, network-restricted sandbox directory.
  - Compares `headSha` against the last indexed `repository_versions` commit to identify added, modified, and deleted files.
- **Output:** List of changed file paths and local workspace handle.

### 5. AST & Semantic Analysis (`code-indexer`)
- **Input:** Changed Java source files + build context (`pom.xml` / `build.gradle`).
- **Processing:**
  - **Tree-sitter Java** parses each modified file into a Concrete Syntax Tree (CST) to extract structural boundaries (classes, interfaces, methods, annotations, imports) and line ranges.
  - **SCIP Java** resolves cross-file semantic symbols (fully qualified names, type signatures, method overrides, call sites) for the affected compilation units.
- **Output:** Normalized `Symbol` and `SymbolReference` records persisted in PostgreSQL.

### 6. Dependency Graph Construction (`dependency-graph`)
- **Input:** Updated `symbols` and `symbol_references` for the repository version.
- **Processing:**
  - Updates directed `dependency_edges` (`CALLS`, `EXTENDS`, `IMPLEMENTS`, `IMPORTS`, `TESTS`) in PostgreSQL.
  - Maps PR diff hunks to modified symbols and executes bounded reverse-dependency traversal (BFS/DFS up to configurable depth) to identify all transitive callers, subclasses, and associated test classes.
- **Output:** `ImpactAnalysis` record containing impacted symbol IDs, edge paths, and blast-radius severity score.

### 7. Vector Embedding (`hybrid-retrieval`)
- **Input:** AST-aligned `code_chunks` derived from newly added or modified symbols.
- **Processing:**
  - Unchanged chunks retain their existing embeddings (content-hash deduplication).
  - Modified/new chunks are sent in batches to the configured embedding provider (`EmbeddingClient`).
- **Output:** `code_embeddings` vectors (`pgvector`) stored alongside chunk metadata.

### 8. Hybrid Retrieval (`hybrid-retrieval`)
- **Input:** Changed symbols, PR diff summary, and blast-radius node IDs.
- **Processing:**
  - Executes three parallel retrieval signals:
    1. **Vector similarity** (`pgvector` cosine distance) against `code_embeddings`.
    2. **Full-text search** (PostgreSQL `tsvector` / GIN) for exact symbol names, error messages, and identifiers.
    3. **Graph expansion** pulling 1-to-2 hop neighbors (callers, interfaces, tests) from `dependency_edges`.
  - Fuses results via **Reciprocal Rank Fusion (RRF)** and packs the highest-ranked snippets within the model's context token budget.
- **Output:** Curated `RetrievalContext` bundle.

### 9. Deterministic Analysis (`review-engine`)
- **Input:** PR diff, ASTs, dependency graph, and static rules.
- **Processing:**
  - Runs fast, deterministic checks (e.g., breaking public API signature changes with un-updated callers, missing `@Override`, untested new public methods, cyclic module dependencies).
- **Output:** Verified `DeterministicFinding` list (high-confidence, zero-hallucination).

### 10. AI Review & Evidence Validation (`review-engine`)
- **Input:** PR diff + `ImpactAnalysis` + `RetrievalContext` + `DeterministicFinding` list.
- **Processing:**
  - Invokes the configured `ReasoningModelClient` with a structured output schema.
  - Validates every AI-proposed finding against actual file paths, line ranges, and symbol names in the checked-out workspace; discards ungrounded claims.
  - Records token counts, latency, and cost in `model_usage`.
- **Output:** Persisted `review_findings` (summary + inline findings + test recommendations).

### 11. GitHub Review Publication & 12. Dashboard
- **GitHub:** Worker posts a consolidated PR review (summary comment + inline line-level comments + link to the Quill dashboard) via the GitHub App installation token.
- **Dashboard:** Frontend queries the Spring Boot backend via TanStack Query to render the interactive React Flow blast-radius graph, finding list, and model telemetry.
