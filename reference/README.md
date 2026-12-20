# Reference Repositories (`reference/`)

> **LICENSE & COMPLIANCE WARNING**
>
> **Every repository and transitive dependency in `reference/` MUST undergo a formal license audit before any code, algorithm, prompt, or design pattern is reused or redistributed in Quill.**
>
> - **Treat all repositories as read-only research material.**
> - **Do NOT copy source files** from `reference/` into `apps/`, `engines/`, or any other Quill directory.
> - **Do NOT modify** cloned reference repositories.
> - **Do NOT commit** cloned repository contents into Quill's Git history (`reference/*` is gitignored, with only `reference/README.md` tracked).
> - **Do NOT clone automatically** via build scripts or CI. Developers clone them manually when conducting architectural research.

---

## Purpose

The `reference/` directory holds local, read-only clones of selected open-source projects studied during Quill's design and engineering phases. Inspecting these codebases helps us evaluate proven architectures, static-analysis pipelines, SCIP integration patterns, hybrid RAG strategies, and PR review UX without reinventing solved problems or introducing unvetted third-party code.

---

## Repository Inventory

| Repository | Official GitHub URL | License | Main Technologies | Audit Status |
| :--- | :--- | :--- | :--- | :--- |
| **PR-Agent** | https://github.com/The-PR-Agent/pr-agent | Apache License 2.0 (returned to Apache-2.0 in Apr 2026; verify tag/commit) | Python, FastAPI/CLI, LLM Orchestration, GitHub/GitLab APIs | Pending Audit |
| **reviewdog** | https://github.com/reviewdog/reviewdog | MIT License | Go, Unified Diff Parsing, GitHub Checks/PR Comments | Pending Audit |
| **SCIP Java** | https://github.com/scip-code/scip-java | Apache License 2.0 | Scala, Java, SemanticDB, SCIP Protocol (Protobuf) | Pending Audit |
| **CodeRAG** | https://github.com/galacticsurfer/coderag | Apache License 2.0 | Python, Tree-sitter, Graph + Vector RAG | Pending Audit |
| **RAG-codebase** | https://github.com/TheYellowDuck/RAG-codebase | Unverified (must inspect `LICENSE` file upon manual clone) | Python / RAG Tooling | Pending Audit |

---

## Detailed Assessment & Reuse Considerations

### 1. PR-Agent (`reference/pr-agent/`)
- **Official URL:** https://github.com/The-PR-Agent/pr-agent
- **License:** Apache License 2.0 (historically transitioned between Apache-2.0 and AGPL-3.0; verify the exact commit/release license header before referencing).
- **Main Technologies:** Python, Git provider integrations, structured LLM prompting, diff chunking.
- **Relevant Components:** PR diff compression/token-budgeting, structured output schemas for line-level review comments, GitHub App webhook handling patterns.
- **Potential Reuse Opportunities:** Architectural patterns for diff hunk formatting, prompt templates for review severity categorization, and comment deduplication strategies.
- **Integration Considerations:** Written in Python; Quill's core backend and review engine are Java 21 / Spring Boot. Patterns will be studied conceptually rather than imported directly.
- **Audit Status:** Pending Audit.

### 2. reviewdog (`reference/reviewdog/`)
- **Official URL:** https://github.com/reviewdog/reviewdog
- **License:** MIT License
- **Main Technologies:** Go, diff parsing, diagnostic formatters (Checkstyle, SpotBugs, PMD, SARIF), GitHub Pull Request Review API.
- **Relevant Components:** Mapping static-analysis line/column diagnostics onto Git diff hunks, filtering findings to modified lines vs. unchanged lines, GitHub inline comment batching.
- **Potential Reuse Opportunities:** Algorithms for diff-line mapping and diagnostic-to-PR-comment translation; potential future CLI/sidecar integration for deterministic linters.
- **Integration Considerations:** Permissive MIT license; could potentially be invoked as an external tool in a sandboxed worker if needed, or its diff-mapping logic reimplemented in Java.
- **Audit Status:** Pending Audit.

### 3. SCIP Java (`reference/scip-java/`)
- **Official URL:** https://github.com/scip-code/scip-java
- **License:** Apache License 2.0
- **Main Technologies:** Scala, Java compiler plugins (`javac`), SemanticDB, SCIP Protobuf schema.
- **Relevant Components:** Semantic indexing of Maven/Gradle Java projects, symbol naming conventions (SCIP symbol strings), cross-file definition/reference emission.
- **Potential Reuse Opportunities:** Direct CLI/tool invocation inside sandboxed indexer workers to generate `.scip` index files, which Quill's `code-indexer` can parse into PostgreSQL symbol and dependency tables.
- **Integration Considerations:** Requires build-tool/JDK alignment with the target repository; must run in an isolated container/sandbox because Maven/Gradle builds can execute arbitrary plugins.
- **Audit Status:** Pending Audit.

### 4. CodeRAG (`reference/coderag/`)
- **Official URL:** https://github.com/galacticsurfer/coderag
- **License:** Apache License 2.0
- **Main Technologies:** Python, Tree-sitter, dependency graph construction, vector embeddings, hybrid retrieval.
- **Relevant Components:** AST-aware chunking boundaries, combining graph neighborhood traversal with vector similarity search.
- **Potential Reuse Opportunities:** Reference benchmarks and architectural ideas for Quill's `hybrid-retrieval` and `dependency-graph` engines.
- **Integration Considerations:** Study chunking heuristics and RRF/ranking weights; reimplement cleanly in Quill's Java architecture.
- **Audit Status:** Pending Audit.

### 5. RAG-codebase (`reference/rag-codebase/`)
- **Official URL:** https://github.com/TheYellowDuck/RAG-codebase
- **License:** Unverified — **must be audited immediately upon manual clone before any inspection for reuse.**
- **Main Technologies:** Codebase chunking, embedding pipelines, retrieval evaluation.
- **Relevant Components:** Repository-level ingestion workflows and retrieval prompting patterns.
- **Potential Reuse Opportunities:** Conceptual comparison of chunking sizes and retrieval top-k strategies.
- **Integration Considerations:** Do not rely on any patterns until license terms are confirmed compatible with Quill's target license.
- **Audit Status:** Pending Audit (License Unverified).
