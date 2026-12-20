# Open-Source License Audit

> **Status:** Phase 0.5 — Completed Audit
> **Policy:** No third-party source code has been copied into Quill. All findings below are based on direct inspection of `LICENSE`, `NOTICE`, build manifests, and source headers in `reference/`.

---

## Summary Matrix

| Repository | Commit SHA | Primary License | Copyright Holder | Commercial Reuse | Direct Code Reuse Permitted? | Quill Classification |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **PR-Agent** | `4cde855` | MIT License | `The PR Agent` (2026) | Yes (repo itself) | Conditional (watch GPL-3.0 `html2text` dep) | Reference / Pattern Study (Python) |
| **reviewdog** | `8b631a1` | MIT License | `haya14busa` (2016) | Yes | Conditional (watch `unquoteCStyle` provenance) | Pattern Study / Optional CLI |
| **scip-java** | `04c993f` | Apache License 2.0 | `Sourcegraph, Inc.` (2022) | Yes | Yes (Apache-2.0) | **External CLI Tool + Bindings** |
| **CodeRAG** | `a3b13ce` | Apache License 2.0 | `CodeRAG contributors` (2026) | Yes | Yes (Apache-2.0, retain `NOTICE`) | **Architectural Blueprint / Reimplement in Java** |
| **RAG-codebase** | `d14a7ec` | **PolyForm Noncommercial 1.0.0** | `George Zhang` (2026) | **NO (Prohibited)** | **NO** | **Strictly Research / Reference-Only** |

---

## 1. PR-Agent (`reference/pr-agent`)

- **Repository:** https://github.com/The-PR-Agent/pr-agent (`main` @ `4cde855327df6ae430543c3a4f69e126844d9325`)
- **License Name:** MIT License (`LICENSE`, `pyproject.toml`)
- **Copyright Holder:** `Copyright (c) 2026 The PR Agent`
- **Commercial Reuse:** Permitted under MIT for `pr-agent` itself.
- **Modification Permissions:** Permitted without restriction.
- **Redistribution Requirements:** Include the copyright notice and MIT permission notice in all copies or substantial portions.
- **Attribution Requirements:** Retain `LICENSE` copyright and permission notice. No `NOTICE` file exists.
- **Copyleft / Restrictions:** None on `pr-agent` source code itself.
- **Important Dependency License Concerns (`pyproject.toml`):**
  - **`html2text==2025.4.15`** (core dependency, imported directly in `pr_agent/algo/utils.py:15`): **GPL-3.0** (strong copyleft). Packaging or linking `pr-agent` as-is in a combined Python distribution triggers GPL-3.0 obligations unless `html2text` is replaced.
  - **`PyGithub>=2.10,<3`** (optional `github` extra): **LGPL-3.0-or-later** (weak copyleft).
  - Remaining core deps (`litellm`, `openai`, `anthropic`, `fastapi`, `pydantic`, `tenacity`, `unidiff`, `Jinja2`, `tiktoken`) are permissive (MIT / Apache-2.0 / BSD).
- **Direct Code Reuse Permitted?** Conditionally yes for `pr-agent`'s own MIT code (excluding `html2text` integration), though language mismatch (Python vs. Java) makes conceptual reuse preferable.
- **Treat as Reference-Only?** **Yes** — study architectural patterns and reimplement in Java.

---

## 2. reviewdog (`reference/reviewdog`)

- **Repository:** https://github.com/reviewdog/reviewdog (`master` @ `8b631a1b732b86ee501df029286cc2ec6ebb1d99`)
- **License Name:** MIT License (`LICENSE`)
- **Copyright Holder:** `Copyright (c) 2016 haya14busa`
- **Commercial Reuse:** Permitted.
- **Modification Permissions:** Permitted.
- **Redistribution Requirements:** Include the copyright notice and MIT permission notice in all copies or substantial portions.
- **Attribution Requirements:** Retain `LICENSE` notice. No `NOTICE` file exists.
- **Copyleft / Restrictions:** None on `reviewdog` itself.
- **Important Dependency License Concerns (`go.mod`, source inspection):**
  - Go module dependencies (`go-github`, `errorformat`, `ghinstallation`, `go-sarif`, `grpc`, `protobuf`, `yaml.v3`) are permissive (MIT / BSD-3-Clause / Apache-2.0).
  - **Provenance Warning (`diff/parse.go:163`):** `unquoteCStyle` is explicitly commented as taken from `git/git` (`quote.c`), which is **GPL-2.0** upstream. Do not copy `diff/parse.go`'s `unquoteCStyle` function.
- **Direct Code Reuse Permitted?** Yes (MIT), excluding `diff/parse.go:unquoteCStyle`, or as a standalone CLI binary.
- **Treat as Reference-Only?** **Yes (for Quill's Java core)** — reimplement diff-filtering and line-mapping algorithms cleanly in Java; optionally invoke `reviewdog` CLI in future CI integrations if needed.

---

## 3. SCIP Java (`reference/scip-java`)

- **Repository:** https://github.com/scip-code/scip-java (`main` @ `04c993f025cba9615a9827e07dcba4f0ba934bfd`)
- **License Name:** Apache License, Version 2.0 (`LICENSE`, `build-logic/src/main/kotlin/scip.maven-publish.gradle.kts`)
- **Copyright Holder:** `Copyright 2022 Sourcegraph, Inc.`
- **Commercial Reuse:** Permitted.
- **Modification Permissions:** Permitted (must carry prominent change notices on modified files).
- **Redistribution Requirements:** Include a copy of `LICENSE`; retain all copyright, patent, trademark, and attribution notices.
- **Attribution Requirements:** Standard Apache-2.0 attribution. No `NOTICE` file exists.
- **Copyleft / Restrictions:** None. Includes Apache-2.0 Section 3 patent grant and defensive patent termination.
- **Important Dependency License Concerns (`gradle/libs.versions.toml`):**
  - Core runtime dependencies (`scip-java-bindings:0.10.0`, `protobuf:4.34.2`, `guava:33.7.2-jre`, `caffeine:3.3.1`, `clikt-jvm:5.2.1`, Kotlin stdlib/Analysis API, `lombok:1.18.48`) are permissive (Apache-2.0 / BSD-3-Clause / MIT).
  - Test-only `junit-jupiter:5.11.4` is EPL-2.0 (not shipped at runtime).
- **Direct Code Reuse Permitted?** **Yes** (Apache-2.0).
- **Treat as Reference-Only?** **No** — invoke `scip-java` CLI as an external indexing tool in sandboxed workers, and adopt `scip-java-bindings` (Apache-2.0) directly in Java to parse `index.scip`.

---

## 4. CodeRAG (`reference/coderag`)

- **Repository:** https://github.com/galacticsurfer/coderag (`main` @ `a3b13ceac38dfd0f420e0dd9e94447675e1a4a69`)
- **License Name:** Apache License, Version 2.0 (`LICENSE`, `pyproject.toml`)
- **Copyright Holder:** `Copyright 2026 CodeRAG contributors` (`NOTICE`)
- **Commercial Reuse:** Permitted.
- **Modification Permissions:** Permitted (carry change notices on modified files).
- **Redistribution Requirements:** Must include `LICENSE` and a readable copy of `NOTICE` (`NOTICE` lines 1–5) in any distributed derivative works.
- **Attribution Requirements:** Retain `NOTICE` and copyright/patent notices.
- **Copyleft / Restrictions:** None (Apache-2.0 patent grant & defensive termination apply).
- **Important Dependency License Concerns (`pyproject.toml`, `docs/licenses.md`):**
  - **`psycopg[binary]>=3.1`** (core Python DB driver): **LGPL-3.0**.
  - **`pylint>=3.2`** (optional `analyzers` extra): **GPL-2.0** (invoked as subprocess only).
  - Other core dependencies (`fastapi`, `pydantic`, `SQLAlchemy`, `pgvector`, `tree-sitter*`, `httpx`) are MIT / BSD-3-Clause / Apache-2.0.
- **Direct Code Reuse Permitted?** **Yes** (Apache-2.0, subject to `NOTICE` retention), though Quill is built in Java 21 rather than Python.
- **Treat as Reference-Only?** **Yes (Architectural Blueprint)** — reimplement its PostgreSQL + `pgvector` + `tsvector` + RRF + `GraphExpander` + `ContextBuilder` design natively in Java.

---

## 5. RAG-codebase (`reference/rag-codebase`)

- **Repository:** https://github.com/TheYellowDuck/RAG-codebase (`main` @ `d14a7ec2559455771ffe14060e165fe896b66c57`)
- **License Name:** **PolyForm Noncommercial License 1.0.0** (`LICENSE`, `pyproject.toml`)
- **Copyright Holder:** `Copyright (c) 2026 George Zhang`
- **Commercial Reuse:** **PROHIBITED.** Permits only noncommercial, personal, or specified noncommercial institutional uses (`LICENSE:63-82`).
- **Modification Permissions:** Permitted *only* for noncommercial purposes.
- **Redistribution Requirements:** Must include license terms/URL and `Required Notice: Copyright (c) 2026 George Zhang — https://github.com/TheYellowDuck`.
- **Attribution Requirements:** `Required Notice:` must accompany any distributed part.
- **Copyleft / Restrictions:** Strictly **Non-Commercial**; incompatible with commercial/enterprise SaaS or OSI-approved open-source distribution.
- **Important Dependency License Concerns (`pyproject.toml`):**
  - Core deps (`anthropic`, `sentence-transformers`, `tree-sitter`, `rank-bm25`, `numpy`) are MIT / Apache-2.0 / BSD-3-Clause; `pathspec` is MPL-2.0; optional `CODERAG_EMBED_TRUST_REMOTE_CODE=1` executes remote HuggingFace model code.
  - **The repository's own PolyForm Noncommercial 1.0.0 license is the blocking constraint.**
- **Direct Code Reuse Permitted?** **NO.**
- **Treat as Reference-Only?** **YES — Strictly Research / Reference-Only.** Do not copy, port, or derive code from this repository. Only high-level academic/industry concepts (BM25 + RRF, Personalized PageRank, Recall@K/MRR/NDCG, bootstrap confidence intervals) may be studied conceptually and implemented independently.
