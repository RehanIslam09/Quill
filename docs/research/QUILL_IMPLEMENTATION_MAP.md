# Quill Implementation Map

> **Status:** Phase 0.5 — Technical Execution Blueprint (Not yet implemented)

This document maps each of Quill's 12 planned components to audited open-source capabilities, reuse decisions, custom engineering scope, required interfaces, and implementation order.

---

## 1. Repository Ingestion (`apps/backend`, `apps/workers`)
- **Exists in OSS:** `PR-Agent` (`github_app.py`), `CodeRAG` (`git/repo.py`, `indexing/ignore.py`, `security/secrets.py`).
- **Reuse:** Pattern-level reuse of HMAC-SHA256 webhook verification, `X-GitHub-Delivery` idempotency, `git ls-files` binary/ignore filtering, and secret file/token redaction.
- **Implement Ourselves:** Spring Boot webhook controller, Redis job queue + distributed lock per `(repository_id, head_sha)`, GitHub App JWT/installation token caching, and sandboxed clone lifecycle.
- **Required Interfaces:** `WebhookVerifier`, `GitWorkspaceManager`, `SecretRedactor`.
- **Dependencies:** Spring Web, Spring Security, Redis, JGit or `git` CLI.
- **Order:** **Step 1 (Phase 1)**.

## 2. Java Code Parsing (`engines/code-indexer`)
- **Exists in OSS:** `CodeRAG` (`TreeSitterParser`), `RAG-codebase` (`LanguageSpec`s — concept only).
- **Reuse:** Adopt Tree-sitter Java grammar (MIT) via JVM bindings; reuse `CodeRAG`'s construct-level AST chunking and `split_identifier()` search-term expansion concepts.
- **Implement Ourselves:** `JavaTreeSitterParser` extracting classes, interfaces, methods, line spans, annotations, and AST-aware `CodeChunk`s.
- **Required Interfaces:** `SyntaxParser`, `AstChunker`, `IdentifierSplitter`.
- **Dependencies:** Tree-sitter Java JVM binding (e.g., `tree-sitter-ng` / Panama FFM).
- **Order:** **Step 2 (Phase 2)**.

## 3. Semantic Indexing (`engines/code-indexer`)
- **Exists in OSS:** `scip-java` (`scip-java` CLI, `scip-javac`, `scip-aggregator`, `scip-java-bindings`).
- **Reuse:** **Invoke `scip-java` CLI** inside sandboxed worker containers; **adopt `scip-java-bindings`** (Apache-2.0) directly to deserialize `index.scip` Protobuf shards/indexes.
- **Implement Ourselves:** `ScipProcessRunner` (containerized execution with timeouts, JDK toolchain selection, Tree-sitter fallback on build failure) and `ScipToSymbolMapper` (aligning SCIP occurrences to Tree-sitter spans).
- **Required Interfaces:** `SemanticIndexer`, `ScipIndexReader`.
- **Dependencies:** `scip-java` CLI binary, `com.sourcegraph:scip-java-bindings` (or equivalent Maven artifact), Protobuf.
- **Order:** **Step 3 (Phase 2)**.

## 4. Symbol Database (`apps/backend`, `engines/code-indexer`)
- **Exists in OSS:** `CodeRAG` (`db/models.py` — `SourceFile`, `Symbol`, `SymbolRelationship`, `SymbolEmbedding`).
- **Reuse:** Adopt `CodeRAG`'s `search_document` + persisted `TSVECTOR` GIN index pattern and dimension-agnostic embedding metadata design.
- **Implement Ourselves:** Flyway migrations for all 14 tables in `INITIAL_SCHEMA.md`, Spring Data JPA / JDBC batch upsert repositories, and SHA-256 incremental diff pruning.
- **Required Interfaces:** `SymbolRepository`, `FileRepository`, `RepositoryVersionStore`.
- **Dependencies:** PostgreSQL 17, `pgvector`, Flyway, Spring Data JPA / JDBC.
- **Order:** **Step 1–2 (Phase 1–2)**.

## 5. Dependency Graph (`engines/dependency-graph`)
- **Exists in OSS:** `scip-java` provides `isImplementation` (inheritance & method overrides); `CodeRAG` provides 1-hop `SymbolRelationship` queries.
- **Reuse:** SCIP's `Relationship.isImplementation` edges; `CodeRAG`'s `TESTS`-edge synthesis heuristic for test files.
- **Implement Ourselves:** **Call-graph derivation** (mapping SCIP reference occurrences into enclosing method `enclosingRange` spans), bounded multi-hop reverse-dependency BFS with cycle detection, edge-type decay, blast-radius scoring, and React Flow JSON subgraph serialization.
- **Required Interfaces:** `CallGraphBuilder`, `DependencyGraphStore`, `BlastRadiusAnalyzer`.
- **Dependencies:** PostgreSQL recursive CTEs / adjacency loader.
- **Order:** **Step 4 (Phase 2)**.

## 6. Hybrid Retrieval (`engines/hybrid-retrieval`)
- **Exists in OSS:** `CodeRAG` (`SymbolRetriever`, `LexicalRetriever`, `SemanticRetriever`, `reciprocal_rank_fusion`, `GraphExpander`, `EmbeddingPipeline`).
- **Reuse:** Reimplement `CodeRAG`'s 3-signal + graph-expansion + RRF ($k=60$) pipeline and content-hash embedding deduplication in Java.
- **Implement Ourselves:** Provider-independent `EmbeddingClient` (OpenAI / HTTP / local), pgvector HNSW query repository, `tsvector` lexical query, RRF merger, and `max`-based 1–2 hop graph expander.
- **Required Interfaces:** `EmbeddingClient`, `VectorRetriever`, `LexicalRetriever`, `SymbolRetriever`, `HybridRetrievalService`.
- **Dependencies:** `pgvector` JDBC/PostgreSQL driver, HTTP client.
- **Order:** **Step 5 (Phase 3)**.

## 7. Context Assembly (`engines/hybrid-retrieval`)
- **Exists in OSS:** `CodeRAG` (`ContextBuilder`), `PR-Agent` (`token_budget.py`, `AttemptTokenBudget`).
- **Reuse:** `CodeRAG`'s priority-tiered packing (`target` -> `changed` -> `implementation` -> `callers` -> `tests` -> `semantic`), line-overlap deduplication, whole-symbol budget enforcement, and prompt-injection-hardened data delimiters.
- **Implement Ourselves:** Java `TokenCounter` + `ContextAssembler` tailored to PR review prompts.
- **Required Interfaces:** `TokenCounter`, `ContextAssembler`.
- **Dependencies:** `jtokkit` (MIT Java tiktoken port) or heuristic estimator.
- **Order:** **Step 5 (Phase 3)**.

## 8. Deterministic Guardrails (`engines/review-engine`)
- **Exists in OSS:** `reviewdog` (`parser/parser.go`, `filter/diff_filter.go`).
- **Reuse:** `reviewdog`'s unified diff-hunk filtering (`ModeAdded`, `ModeDiffContext`) and diagnostic-to-line mapping concepts.
- **Implement Ourselves:** Java unified diff parser, diff-hunk-to-symbol mapper, breaking public API signature detector (using `dependency-graph` callers), untested public method detector, and architectural boundary checks.
- **Required Interfaces:** `DiffParser`, `DeterministicRule`, `DeterministicAnalyzer`.
- **Dependencies:** `engines/dependency-graph`, `java-diff-utils` (Apache-2.0).
- **Order:** **Step 6 (Phase 3)**.

## 9. AI Review Orchestration (`engines/review-engine`)
- **Exists in OSS:** `PR-Agent` (`litellm_ai_handler.py`, `pr_reviewer.py`, `output_models.py`), `RAG-codebase` (`verify/faithfulness.py` — concept only).
- **Reuse:** `PR-Agent`'s `Retry-After`-aware backoff, fail-fast on 4xx, cross-model fallback chain, and strict schema validation; `RAG-codebase`'s structural citation-verification concept.
- **Implement Ourselves:** Provider-independent `ReasoningModelClient`, structured JSON output schema, **Evidence Validation Gate** (verifying cited files, line bounds, and symbols against indexed repo truth), `model_usage` telemetry, and test recommendation synthesis.
- **Required Interfaces:** `ReasoningModelClient`, `EvidenceValidator`, `ReviewOrchestrator`.
- **Dependencies:** Spring WebClient / `java.net.http.HttpClient`, Jackson, Resilience4j.
- **Order:** **Step 7 (Phase 3)**.

## 10. GitHub Comment Publishing (`apps/workers`)
- **Exists in OSS:** `reviewdog` (`service/github/github.go`), `PR-Agent` (`github_provider.py`).
- **Reuse:** `reviewdog`'s batched `CreateReview` (max 30 inline comments + file-level fallback + overflow summary), HTML metacomment + FNV-1a fingerprint deduplication, and stale-comment cleanup.
- **Implement Ourselves:** Java `GitHubReviewPublisher` using GitHub App installation tokens.
- **Required Interfaces:** `ReviewPublisher`, `CommentDeduplicator`.
- **Dependencies:** GitHub REST API client (`kohsuke/github-api` or typed Spring `RestClient`).
- **Order:** **Step 8 (Phase 3)**.

## 11. Evaluation Framework (`benchmarks/evaluation`)
- **Exists in OSS:** `RAG-codebase` (`eval/metrics.py`, `eval/bootstrap.py`, `eval/run.py` — **research-only, PolyForm-NC**); `CodeRAG` (`evaluation_runs` table).
- **Reuse:** Conceptual methodology only: `Recall@K`, `MRR`, `NDCG@K`, paired bootstrap confidence intervals, and ablation ladders. **Zero code copied from `RAG-codebase`.**
- **Implement Ourselves:** Clean evaluation harness in `benchmarks/evaluation/` and curated Java PR datasets in `benchmarks/datasets/`.
- **Required Interfaces:** `BenchmarkRunner`, `RetrievalMetricsCalculator`.
- **Dependencies:** Python or Java test runner (internal tooling only).
- **Order:** **Step 9 (Phase 4)**.

## 12. Frontend Visualization (`apps/frontend`)
- **Exists in OSS:** None of the 5 audited repositories provide an interactive dependency/blast-radius UI.
- **Reuse:** None.
- **Implement Ourselves:** Complete React 19 + TypeScript + Vite + Tailwind CSS v4 + shadcn/ui + React Flow (`@xyflow/react`) dashboard for interactive blast-radius exploration, finding inspection, and model telemetry.
- **Required Interfaces:** Typed REST API client + TanStack Query hooks + Zustand graph selection state.
- **Dependencies:** React 19, `@xyflow/react` v12+, TanStack Query, Zustand, React Router.
- **Order:** **Step 10 (Phase 1 scaffold → Phase 4 full UI)**.
