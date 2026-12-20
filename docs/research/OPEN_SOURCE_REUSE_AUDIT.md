# Open-Source Reuse Audit & Technical Comparison

> **Status:** Phase 0.5 — Completed Audit

---

## 1. Executive Summary

Across the five audited repositories, **`scip-java`** (Apache-2.0) and **`CodeRAG`** (Apache-2.0) provide the highest direct engineering leverage for Quill, followed by **`reviewdog`** (MIT) and **`PR-Agent`** (MIT) for PR diff-mapping and LLM orchestration patterns. **`RAG-codebase`** is restricted by **PolyForm Noncommercial 1.0.0** and is classified strictly as non-code research/reference-only.

- **Adopt / Integrate Directly:** `scip-java` (external CLI tool in sandboxed workers + `scip-java-bindings` Java library to parse `index.scip`).
- **Reimplement Natively in Java (Core Blueprint):** `CodeRAG`'s PostgreSQL + `pgvector` + `tsvector` + RRF + 1-hop `GraphExpander` + `ContextBuilder` + secret-redaction pipeline, plus `reviewdog`'s diff-line filtering and meta-comment deduplication, and `PR-Agent`'s retry/fallback and structured output validation.
- **Do Not Use (Code):** `RAG-codebase` (noncommercial license) and `PR-Agent`'s `html2text` (GPL-3.0).

---

## 2. Component Comparison Matrix

| Capability | PR-Agent | reviewdog | SCIP Java | CodeRAG | RAG-codebase |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Repo Ingestion** | GitHub API diff fetching | Git diff / GitHub API | Full Maven/Gradle/Bazel build | `git ls-files`, binary/secret skip | Local walk + `pathspec` |
| **AST Parsing** | None (diff-only) | None (diagnostic parser) | `javac` AST (`TreePathScanner`) | Tree-sitter (`PythonParser`, `TreeSitterParser`) | Tree-sitter (18 `LanguageSpec`s) |
| **Semantic Indexing** | None | None | **Full (`scip-javac` + `scip-aggregator`)** | Heuristic (`self.`, unique name) | Heuristic 4-pass resolution |
| **Dependency Graph** | None | None | Inheritance & override edges only | `SymbolRelationship` in Postgres | In-memory `CodeGraph` + PPR |
| **Hybrid Retrieval** | None | None | None | **Symbol + `tsvector` + `pgvector` + RRF** | BM25 + dense + RRF + PPR |
| **Vector Search** | None | None | None | **`pgvector` (`<=>` cosine)** | In-memory numpy / `hnswlib` |
| **PR Integration** | **Full (webhooks, inline, labels)** | **Full (inline, checks, dedup)** | None | None | None |
| **Review Generation** | **Full (YAML/Pydantic, multi-chunk)** | Diagnostic formatting only | None | Context assembly only | Citation generation + verification |
| **Evaluation** | None | None | None | Eval tables (`evaluation_runs`) | **Recall@K, MRR, NDCG, Bootstrap CI** |
| **Observability** | Basic logging / chunk progress | CLI exit codes & annotations | `--verbose` diagnostics | `structlog`, `prometheus-client`, telemetry tables | Benchmark ablation scripts |
| **Security** | HMAC webhook, `SandboxedEnvironment` | Secret env stripping in runners | None (runs build plugins!) | **Secret redaction, `repo_id` scoping** | `CODERAG_EMBED_TRUST_REMOTE_CODE` risk |

---

## 3. Reuse Classification

| Classification | Components | Rationale |
| :--- | :--- | :--- |
| **A. Adopt directly as external dependency** | `scip-java-bindings` (`0.10.0`, Apache-2.0); Tree-sitter Java bindings (MIT) | Official, permissive JVM/native libraries; eliminates custom Protobuf/parser maintenance. |
| **B. Integrate as independent tool or service** | `scip-java` CLI (`index` + `aggregate`, Apache-2.0) | Compiler-accurate Java semantic indexing via `javac` plugin; must run in sandboxed worker containers. |
| **C. Reimplement in Java using same concepts** | `CodeRAG` retrieval/schema/redaction; `reviewdog` diff-filter & comment dedup; `PR-Agent` retry/fallback & structured validation | Keeps Quill a cohesive Java 21 / Spring Boot platform without Python/Go sidecars or LGPL/GPL deps. |
| **D. Study for architectural inspiration only** | `RAG-codebase` (evaluation metrics, bootstrap CIs, citation verification, PPR); `PR-Agent` prompt templates | `RAG-codebase` is PolyForm-Noncommercial; `PR-Agent` prompts are Python/TOML-coupled. |
| **E. Do not use** | `RAG-codebase` code; `pr-agent`'s `html2text` (GPL-3.0); `reviewdog`'s `unquoteCStyle` (GPLv2 provenance); `coderag`'s `pylint` (GPL-2.0) & `psycopg` (LGPL-3.0) | Licensing incompatibility (PolyForm-NC, GPL) or language/runtime mismatch. |

---

## 4. Quill Integration Map

| Component | Source Repo | Source File / Module | Lang | What It Does | Quill Integration | Adapter? | License | Est. Time Saved |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **SCIP Java Indexer** | `scip-java` | `scip-java/.../IndexCommand.kt`, `scip-javac/.../ScipPlugin.java`, `scip-aggregator/.../ScipAggregator.java` | Kotlin / Java | Emits `.scip` shards via `javac` and merges into `index.scip` | Invoke `scip-java` CLI in sandboxed worker; parse output with `scip-java-bindings` | Yes (`ScipProcessRunner` + `ScipIndexReader`) | Apache-2.0 | ~4–6 weeks (est.) |
| **Tree-sitter Symbol & Chunk Parser** | `coderag` | `src/coderag/parsing/treesitter.py`, `src/coderag/core/text.py` | Python | Spec-driven AST chunking + identifier splitting | Reimplement `JavaTreeSitterParser` + `IdentifierSplitter` in Java | N/A (reimplemented) | Apache-2.0 (`NOTICE`) | ~1–2 weeks (est.) |
| **Hybrid Retrieval & RRF** | `coderag` | `src/coderag/retrieval/{symbol,lexical,semantic,fusion,graph}.py` | Python | Exact symbol + `tsvector` + `pgvector` + RRF + 1-hop graph | Reimplement in `engines/hybrid-retrieval` over PostgreSQL | N/A (reimplemented) | Apache-2.0 (`NOTICE`) | ~2–3 weeks (est.) |
| **Token-Budget Context Builder** | `coderag` | `src/coderag/context/builder.py` | Python | Tiered priority packing without mid-symbol truncation | Reimplement in `engines/hybrid-retrieval` | N/A (reimplemented) | Apache-2.0 (`NOTICE`) | ~1 week (est.) |
| **Secret Redaction** | `coderag` | `src/coderag/security/secrets.py` | Python | Skips secret files and redacts keys/tokens pre-index | Reimplement in `engines/code-indexer` | N/A (reimplemented) | Apache-2.0 (`NOTICE`) | ~2–3 days (est.) |
| **Diff-Line Filter & Dedup** | `reviewdog` | `filter/diff_filter.go`, `filter/filter.go`, `service/github/github.go` | Go | Maps diagnostics to diff hunks + FNV-1a/metacomment dedup | Reimplement in `engines/review-engine` & `apps/workers` | N/A (reimplemented) | MIT (avoid `unquoteCStyle`) | ~1–2 weeks (est.) |
| **Webhook, Retry & AI Fallback** | `pr-agent` | `pr_agent/servers/github_app.py`, `pr_agent/algo/ai_handlers/litellm_ai_handler.py` | Python | HMAC + delivery dedup, `Retry-After` backoff, model fallback | Reimplement in `apps/backend` & `engines/review-engine` | N/A (reimplemented) | MIT (avoid `html2text`) | ~1–2 weeks (est.) |

---

## 5. Missing Capabilities (Quill's Independent Engineering)

None of the five audited repositories provide these core Quill requirements:

1. **SCIP-to-Call-Graph Derivation:** `scip-java` sets `enclosingRange = null` on references and emits no `CALLS` edges; Quill must map reference occurrences into enclosing method spans and combine them with `isImplementation` overrides to derive static/polymorphic call graphs.
2. **Multi-Hop Reverse-Dependency Blast Radius:** `CodeRAG` only performs 1-hop expansion; Quill needs bounded multi-hop BFS with cycle detection, edge-type decay, and `TESTS` coverage gap detection.
3. **Incremental SCIP Indexing:** `scip-java` forces `clean` full builds; Quill must pair fast Tree-sitter incremental updates with scoped/cached SCIP indexing.
4. **Java-Specific Deterministic Guardrails:** Breaking public API signature detection against callers, untested public method checks, and architectural boundary rules.
5. **AI Evidence Validation Against AST/SCIP:** Verifying AI-cited file paths, line ranges, and symbol names against indexed repository truth before publishing.
6. **Interactive Blast-Radius Dashboard:** React 19 + React Flow visualization of impacted symbols, call paths, and findings.

---

## 6. Technical Risks

- **Runtime Compatibility & JDK Exports:** `scip-javac` reflects on `BasicJavacTask.getContext()` and requires `--add-exports` for `jdk.compiler/com.sun.tools.javac.*` on Java 17/21/25. Target repositories using older JDKs (8/11/17) may require configurable JDK toolchains in worker containers.
- **Build-Time Code Execution (Security):** `scip-java` executes Maven/Gradle builds, which can run arbitrary plugins/annotation processors. Workers must run in ephemeral, unprivileged, network-restricted containers.
- **Performance Constraints:** Full `scip-java` builds on large multi-module repos can take minutes and consume significant RAM; requires bounded JVM heap, timeouts, and Tree-sitter fallback when builds fail.
- **License Contamination Risk:** Copying `RAG-codebase` (PolyForm-NC), `html2text` (GPL-3.0), `pylint` (GPL-2.0), or `reviewdog`'s `unquoteCStyle` (GPLv2 provenance) would create legal blockers. Mitigated by strict reimplementation in Java and zero Python sidecar adoption.
