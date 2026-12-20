# ADR-001: Open-Source Reuse & Integration Strategy

- **Status:** Accepted (Phase 0.5)
- **Date:** 2026-12-15
- **Context:** Following the acquisition and source-level/license audit of `pr-agent`, `reviewdog`, `scip-java`, `coderag`, and `rag-codebase`, Quill must establish binding architectural and licensing boundaries before Phase 1 implementation begins.

---

## Decisions

### 1. SCIP Java Integration
- **Decision:** Integrate `scip-java` (Apache-2.0) as an **external CLI tool** executed inside sandboxed worker containers, and adopt **`scip-java-bindings`** (Apache-2.0) in Java to parse the resulting `index.scip` Protobuf output.
- **Rejected Alternatives:**
  - *Embedding `scip-javac` directly into the backend JVM:* Rejected because `scip-javac` requires `--add-exports` to internal `jdk.compiler` APIs and target repos may require different JDK versions and execute arbitrary Maven/Gradle plugins.
  - *Writing a custom Java semantic compiler:* Rejected due to massive engineering cost (months of work saved).
- **Trade-offs:** `scip-java` forces `clean` full builds (no incremental indexing) and omits `CALLS` edges (`enclosingRange = null` on references). Quill must run `scip-java` asynchronously with timeouts/Tree-sitter fallback and derive call graphs itself from occurrence containment + `isImplementation` overrides.

### 2. Tree-sitter Integration
- **Decision:** Adopt **Tree-sitter Java** (MIT) directly in `engines/code-indexer` via JVM bindings, reimplementing `CodeRAG`'s construct-level AST chunking and identifier splitting (`split_identifier`) in Java.
- **Rejected Alternatives:**
  - *Using `javac`/JavaParser alone:* `javac` fails on uncompilable/partial PRs; JavaParser is slower and single-language (Quill plans TypeScript/Python/Go later).
  - *Copying `RAG-codebase`'s `chunker.py`:* Rejected due to **PolyForm Noncommercial 1.0.0** license.
- **Trade-offs:** Requires managing native Tree-sitter shared libraries across OS targets (Linux containers + Windows/macOS dev).

### 3. Graph Storage
- **Decision:** Store the dependency graph in **PostgreSQL relational tables** (`symbols` and `dependency_edges` with covering indexes) and perform bounded multi-hop BFS via recursive CTEs or scoped in-memory adjacency loading.
- **Rejected Alternatives:**
  - *Dedicated graph database (Neo4j / Memgraph):* Rejected to avoid operating a separate database, eventual consistency between graph and vector/relational stores, and extra infrastructure complexity.
  - *In-memory-only graph (`RAG-codebase`'s `CodeGraph`):* Rejected because large repos and concurrent PRs require persistent, version-scoped storage.
- **Trade-offs:** Deep (>5 hop) global graph analytics are slower in SQL than in Neo4j, which is acceptable because PR blast-radius traversal is bounded (2–4 hops) from a small set of changed symbols.

### 4. Hybrid Retrieval Implementation
- **Decision:** Reimplement **`CodeRAG`'s** Apache-2.0 hybrid retrieval architecture natively in Java (`engines/hybrid-retrieval`): exact symbol matching + PostgreSQL `tsvector` GIN full-text search + `pgvector` HNSW cosine similarity + Reciprocal Rank Fusion ($k=60$) + `max`-based 1-hop graph expansion + tiered `ContextBuilder`. Retain Apache-2.0 `NOTICE` attribution where architectural patterns are directly derived.
- **Rejected Alternatives:**
  - *Running `CodeRAG` as a Python microservice:* Rejected due to dual-ORM/schema drift, IPC latency, and `CodeRAG`'s `psycopg` (LGPL-3.0) / optional `pylint` (GPL-2.0) dependencies.
  - *Porting `RAG-codebase`:* Rejected due to **PolyForm Noncommercial 1.0.0** license.
- **Trade-offs:** Slightly more upfront Java implementation (~3–4 weeks) in exchange for single-runtime simplicity, ACID transactions, and clean licensing.

### 5. PR Review Integration & Publishing
- **Decision:** Reimplement **`reviewdog`'s** (MIT) diff-hunk filtering, line-number mapping, batched `CreateReview` publishing, and FNV-1a/metacomment deduplication—alongside **`PR-Agent`'s** (MIT) webhook verification, `Retry-After` backoff, cross-model fallback, and strict schema validation—natively in Java.
- **Rejected Alternatives:**
  - *Running `PR-Agent` as a Python service:* Rejected due to **GPL-3.0** base dependency (`html2text==2025.4.15`), lack of codebase graph/SCIP awareness, and cross-service complexity.
  - *Copying `reviewdog/diff/parse.go:unquoteCStyle`:* Explicitly prohibited due to upstream `git/git` GPLv2 provenance.
- **Trade-offs:** Must maintain our own Java unified diff parser and GitHub Review API client.

### 6. Evaluation Framework
- **Decision:** Build an independent evaluation harness in `benchmarks/evaluation/` implementing standard IR metrics (`Recall@K`, `MRR`, `NDCG@K`) and paired bootstrap confidence intervals, inspired conceptually by `RAG-codebase`'s evaluation methodology.
- **Rejected Alternatives:**
  - *Reusing `RAG-codebase`'s `coderag/eval/` code:* Strictly prohibited by **PolyForm Noncommercial 1.0.0**.
- **Trade-offs:** Requires writing ~1–2 weeks of evaluation scripts from scratch, ensuring 100% clean IP.

### 7. Java vs. Python Service Boundaries
- **Decision:** Keep Quill's entire core runtime (`apps/backend`, `apps/workers`, `engines/*`) in **Java 21 / Spring Boot 4.x** (plus `scip-java` as a sandboxed CLI subprocess). **Do not introduce a Python microservice in Phases 1–3.**
- **Rejected Alternatives:**
  - *Hybrid Java control plane + Python AI/RAG worker:* Rejected because it splits database migrations/models across two languages, adds gRPC/HTTP serialization overhead, and introduces Python copyleft dependency risks (`html2text` GPL-3.0, `psycopg` LGPL-3.0).
- **Trade-offs:** Java's AI/ML ecosystem is smaller than Python's (e.g., no local `sentence-transformers` without ONNX/HTTP), which is mitigated by Quill's provider-independent `EmbeddingClient` and `ReasoningModelClient` HTTP adapters. Should local Python-only ML models be needed in Phase 4+, an isolated inference sidecar can be added behind `EmbeddingClient` without altering core boundaries.
