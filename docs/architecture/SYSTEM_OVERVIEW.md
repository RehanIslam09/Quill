# System Overview

> **Status:** Phase 0 — Architectural Blueprint (Not yet implemented)

## 1. Product Architecture

Quill is an autonomous pull request review and codebase impact analysis platform built around a **modular monolith + asynchronous worker** architecture. Rather than evaluating a pull request solely on its raw Git diff, Quill constructs a persistent structural and semantic model of each onboarded repository.

When a pull request arrives, Quill combines:

1. **Syntactic & Semantic Code Intelligence** (Tree-sitter + SCIP Java) to understand exact symbol definitions and cross-file references.
2. **Dependency Graph Traversal** to compute the downstream and upstream blast radius of modified symbols.
3. **Hybrid Retrieval** (vector similarity + full-text search + graph neighborhood expansion) to gather relevant tests, callers, and architectural contracts.
4. **Deterministic Guardrails + AI Reasoning** to produce evidence-backed review findings and test recommendations.
5. **Interactive Visualization** via a React Flow dashboard for exploring dependency impact.

```mermaid
flowchart TB
    GH["GitHub (Webhooks and PR API)"]
    FE["Frontend Dashboard (React 19 + React Flow)"]
    BE["Spring Boot Backend (Control Plane and REST API)"]
    REDIS["Redis (Job Queue and Cache)"]
    WK["Background Workers (Sandboxed Execution)"]

    subgraph ENGINES["Core Intelligence Engines (Modular Java Libraries)"]
        CI["Code Indexer (Tree-sitter + SCIP)"]
        DG["Dependency Graph Engine"]
        HR["Hybrid Retrieval Engine"]
        RE["Review Engine"]
    end

    PG["PostgreSQL + pgvector (Relational, Graph, and Vector Store)"]
    AI["External AI and Embedding Providers (Provider-Independent)"]

    GH -->|"Webhook Events"| BE
    FE <-->|"REST API / JSON"| BE
    BE <-->|"Read/Write State"| PG
    BE -->|"Enqueue Jobs"| REDIS
    REDIS -->|"Dequeue Jobs"| WK
    WK --> CI
    WK --> DG
    WK --> HR
    WK --> RE
    ENGINES <-->|"Persist and Query"| PG
    HR -->|"Embeddings API"| AI
    RE -->|"Reasoning API"| AI
    WK -->|"Publish PR Review"| GH
```

---

## 2. Major System Components

| Component | Location | Primary Responsibility |
| :--- | :--- | :--- |
| **Backend Control Plane** | `apps/backend` | GitHub webhook ingestion, signature verification, REST APIs for dashboard, job orchestration, authentication. |
| **Background Workers** | `apps/workers` | Sandboxed repository checkout, running indexing/analysis/review pipelines off the HTTP request thread. |
| **Frontend Dashboard** | `apps/frontend` | Interactive blast-radius graph visualization, PR review inspection, repository status, and telemetry views. |
| **Code Indexer** | `engines/code-indexer` | Tree-sitter AST parsing, SCIP Java semantic indexing, symbol extraction, and incremental diff indexing. |
| **Dependency Graph Engine** | `engines/dependency-graph` | Directed graph construction, persistence in PostgreSQL, reverse-dependency traversal, and blast-radius scoring. |
| **Hybrid Retrieval Engine** | `engines/hybrid-retrieval` | AST-aware chunking, embedding generation, pgvector + full-text search, graph expansion, and Reciprocal Rank Fusion. |
| **Review Engine** | `engines/review-engine` | Diff-to-symbol mapping, deterministic checks, AI reasoning orchestration, evidence validation, and comment formatting. |
| **Data & Queue Tier** | `infrastructure/` | PostgreSQL (with `pgvector`) for relational/graph/vector persistence; Redis for job queues, locks, and caching. |

---

## 3. Communication Patterns

- **External Ingress (GitHub → Backend):** HTTPS webhooks authenticated via HMAC-SHA256 (`X-Hub-Signature-256`). Backend acknowledges receipt within milliseconds (`202 Accepted`) after persisting the job record and pushing a message to Redis.
- **Dashboard ↔ Backend:** Synchronous REST/JSON over HTTPS, protected by session/JWT authentication. Read-heavy queries (graph subgraphs, review findings) are served directly from PostgreSQL and Redis caches.
- **Backend → Workers:** Asynchronous producer-consumer pattern via Redis queues. Workers are stateless and scale horizontally; PostgreSQL acts as the durable source of truth for job state.
- **Workers ↔ Engines:** In-process modular library invocations (clean Java interfaces), avoiding premature network/RPC overhead while preserving strict module boundaries.
- **Engines ↔ AI Providers:** Synchronous outbound HTTPS calls behind provider-independent adapter interfaces (`EmbeddingClient`, `ReasoningModelClient`) with timeouts, retries, and circuit breakers.

---

## 4. Synchronous vs. Asynchronous Processing

| Operation | Execution Mode | Rationale |
| :--- | :--- | :--- |
| GitHub webhook receipt & validation | **Synchronous** | GitHub enforces strict webhook response timeouts (~10s); must acknowledge immediately. |
| Dashboard queries (PR findings, graph views) | **Synchronous** | Interactive UI requires low-latency reads from pre-computed PostgreSQL tables. |
| Full repository indexing | **Asynchronous** | Cloning, compiling/SCIP indexing, and embedding thousands of chunks can take minutes. |
| Pull request impact & review pipeline | **Asynchronous** | Involves incremental indexing, graph traversal, retrieval, and LLM inference. |
| GitHub review comment publication | **Asynchronous** | Executed at the end of the worker pipeline with retry handling for GitHub API rate limits. |

---

## 5. Repository Ingestion Lifecycle

```mermaid
sequenceDiagram
    participant GH as GitHub
    participant BE as Backend API
    participant Q as Redis Queue
    participant WK as Worker
    participant CI as Code Indexer
    participant DG as Dependency Graph
    participant HR as Hybrid Retrieval
    participant DB as PostgreSQL + pgvector

    GH->>BE: Installation / Repository Onboard Event
    BE->>DB: Create repository and indexing job (PENDING)
    BE->>Q: Enqueue INDEX_REPOSITORY job
    BE-->>GH: 202 Accepted

    Q->>WK: Deliver INDEX_REPOSITORY job
    WK->>DB: Update job status (RUNNING)
    WK->>GH: Shallow clone default branch (sandboxed)
    WK->>CI: Parse AST (Tree-sitter) + Semantic Index (SCIP Java)
    CI->>DB: Upsert files, symbols, symbol_references
    WK->>DG: Build directed dependency edges
    DG->>DB: Persist dependency_edges
    WK->>HR: Generate AST-aware chunks and embeddings
    HR->>DB: Store code_chunks and code_embeddings
    WK->>DB: Mark repository_version READY and job COMPLETED
```

---

## 6. Pull Request Analysis Lifecycle

```mermaid
sequenceDiagram
    participant GH as GitHub
    participant BE as Backend API
    participant Q as Redis Queue
    participant WK as Worker
    participant RE as Review Engine
    participant DG as Dependency Graph
    participant HR as Hybrid Retrieval
    participant AI as AI Provider
    participant DB as PostgreSQL + pgvector

    GH->>BE: pull_request webhook (opened / synchronize)
    BE->>DB: Persist pull_request and review_job (PENDING)
    BE->>Q: Enqueue ANALYZE_PR job
    BE-->>GH: 202 Accepted

    Q->>WK: Dequeue ANALYZE_PR job
    WK->>RE: Fetch PR diff and changed files
    RE->>DB: Map diff hunks to modified symbols
    RE->>DG: Compute reverse-dependency blast radius
    DG-->>RE: Impacted symbols, callers, and tests
    RE->>HR: Retrieve hybrid context within token budget
    HR-->>RE: Ranked code chunks and test files
    RE->>RE: Run deterministic guardrails
    RE->>AI: Request structured review findings
    AI-->>RE: Structured findings JSON
    RE->>RE: Validate citations and evidence against repo state
    RE->>DB: Save impact_analysis, review_findings, model_usage
    RE->>GH: Post summary and inline review comments
    WK->>DB: Mark review_job COMPLETED
```
