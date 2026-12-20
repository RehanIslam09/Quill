# Quill

**Autonomous Pull Request Review & Codebase Impact Analysis Platform**

> **Development Status:** **Phase 1B — Infrastructure & Java Multi-Module Foundation (Active Development)**
> Local PostgreSQL (`pgvector`) + Redis infrastructure and the Java 21 / Spring Boot 4.0.x Maven multi-module foundation are established. Application features (GitHub webhooks, code indexing, dependency graph, hybrid retrieval, AI review, and frontend UI) are not yet implemented.

---

## Purpose & Problem Statement

Conventional AI code reviewers inspect a pull request almost exclusively through its raw Git diff. Without understanding how modified classes, methods, and interfaces fit into the rest of the repository, diff-only reviewers miss:

- Breaking changes to downstream callers across other modules.
- Subtle contract violations against interfaces or base classes.
- Missing or impacted test coverage elsewhere in the codebase.

**Quill** solves this by building a persistent structural and semantic model of an entire software repository—combining syntactic AST parsing, semantic symbol resolution, directed dependency graphs, and hybrid vector + lexical retrieval—to deliver evidence-backed PR reviews and interactive blast-radius visualization.

## Core Differentiator

Instead of treating a PR as isolated text, Quill:

1. Maps diff hunks to exact **symbols** using Tree-sitter and SCIP.
2. Traverses a **directed dependency graph** to compute the transitive blast radius (callers, implementations, and affected tests).
3. Performs **hybrid retrieval** (pgvector similarity + full-text search + graph expansion + Reciprocal Rank Fusion) within a strict token budget.
4. Runs **deterministic static/architectural guardrails** before invoking provider-independent AI reasoning.
5. Validates AI findings against actual repository evidence before publishing to GitHub or rendering in the dashboard.

Initial language support targets **Java**, with planned future support for TypeScript, Python, and Go.

---

## Planned Architecture

Quill is designed as a **modular monolith + asynchronous worker** platform:

- **Control Plane (`apps/backend`):** Spring Boot API server handling GitHub webhooks, authentication, job scheduling, and dashboard queries.
- **Background Workers (`apps/workers`):** Sandboxed workers executing repository indexing, graph construction, hybrid retrieval, and review generation off the HTTP path.
- **Core Intelligence Engines (`engines/`):**
  - `code-indexer`: Tree-sitter Java + SCIP Java parsing & incremental indexing.
  - `dependency-graph`: Directed graph modeling & reverse-dependency blast-radius traversal.
  - `hybrid-retrieval`: AST-aware chunking, embeddings, `pgvector` + FTS + graph expansion, RRF.
  - `review-engine`: Diff mapping, deterministic checks, AI reasoning, evidence validation, test recommendations.
- **Dashboard (`apps/frontend`):** Interactive React Flow dependency graph and review explorer.

See [System Overview](docs/architecture/SYSTEM_OVERVIEW.md), [Data Flow](docs/architecture/DATA_FLOW.md), and [Engine Boundaries](docs/architecture/ENGINE_BOUNDARIES.md) for full architectural blueprints.

---

## Planned Technology Stack

| Layer | Planned Technologies |
| :--- | :--- |
| **Backend** | Java 21 (LTS), Spring Boot 4.x, Maven, Spring Web, Spring Security, Spring Data JPA, Bean Validation, Spring Actuator |
| **Frontend** | React 19, TypeScript, Vite, Tailwind CSS v4, shadcn/ui, React Flow (`@xyflow/react`), TanStack Query, Zustand, React Router |
| **Code Intelligence** | Tree-sitter Java, SCIP Java, PostgreSQL 17, `pgvector`, PostgreSQL Full-Text Search (or Apache Lucene) |
| **Infrastructure** | Redis 7, Docker, Docker Compose, PostgreSQL |
| **AI Infrastructure** | Provider-independent model & embedding adapters, structured outputs, token/cost telemetry |
| **Testing** | JUnit 5, Mockito, Testcontainers, Vitest, React Testing Library, Playwright |

*(Exact dependency versions will be locked as each module is bootstrapped in Phase 1+.)*

---

## Monorepo Structure

```text
Quill/
├── apps/
│   ├── backend/          # Spring Boot control plane & REST API (planned)
│   ├── frontend/         # React 19 + React Flow dashboard (planned)
│   └── workers/          # Asynchronous sandboxed pipeline workers (planned)
├── engines/
│   ├── code-indexer/     # Tree-sitter + SCIP Java indexing (planned)
│   ├── dependency-graph/ # Directed graph & blast-radius engine (planned)
│   ├── hybrid-retrieval/ # Vector + FTS + Graph RAG (planned)
│   └── review-engine/    # Guardrails, AI reasoning & validation (planned)
├── infrastructure/       # Docker, PostgreSQL, Redis & monitoring configs
├── reference/            # Read-only local reference repos (gitignored; see policy)
├── docs/                 # Architecture, database schema, ADRs & dev guidelines
├── benchmarks/           # Evaluation datasets, harnesses & reports
├── scripts/              # Developer & CI utility scripts
├── tests/                # Cross-cutting integration, E2E & performance tests
├── .github/              # CI workflows & issue templates
├── .env.example          # Environment variable template
├── docker-compose.yml    # Local PostgreSQL (pgvector) & Redis scaffold
├── Makefile              # Developer task runner
└── CONTRIBUTING.md       # Contribution workflow & standards
```

---

## Roadmap

- **Phase 0 (Current):** Monorepo foundation, architectural blueprints, conceptual database schema, security & scalability design, and engineering standards.
- **Phase 1:** Infrastructure bootstrap (PostgreSQL + `pgvector`, Redis, Flyway migrations), Spring Boot backend skeleton, GitHub App webhook ingestion, and React frontend scaffold.
- **Phase 2:** `code-indexer` (Tree-sitter Java + SCIP Java) and `dependency-graph` (persistence + reverse-dependency blast radius).
- **Phase 3:** `hybrid-retrieval` (AST chunking, embeddings, RRF) and `review-engine` (deterministic guardrails + provider-independent AI reasoning + evidence validation).
- **Phase 4:** Interactive React Flow blast-radius dashboard, benchmark evaluation suite, and multi-language expansion.

---

## Development Setup Prerequisites

- **Java:** JDK 21 (LTS)
- **Build Tool:** Maven 3.9+ (or Maven Wrapper once initialized)
- **Node.js:** Node.js 20+ / 22+ and npm/pnpm
- **Containers:** Docker Desktop & Docker Compose v2
- **Version Control:** Git

Copy `.env.example` to `.env` and follow [docs/development/LOCAL_SETUP.md](docs/development/LOCAL_SETUP.md) to start PostgreSQL (`pgvector`) and Redis, then see [docs/development/JAVA_BACKEND_SETUP.md](docs/development/JAVA_BACKEND_SETUP.md) to build and run the Java modules:

```powershell
Copy-Item .env.example .env
docker compose up -d
.\mvnw.cmd clean verify
```

---

## Reference Repository Policy

The `reference/` directory is reserved for **read-only** local clones of open-source projects studied during design (PR-Agent, reviewdog, SCIP Java, CodeRAG, RAG-codebase). Reference repositories are excluded from Git tracking, must not be modified, and **must undergo a formal license audit before any code or pattern is reused**. See [reference/README.md](reference/README.md).

---

## Contributing

Please read [CONTRIBUTING.md](CONTRIBUTING.md) and [docs/development/DEVELOPMENT_GUIDELINES.md](docs/development/DEVELOPMENT_GUIDELINES.md) before submitting pull requests.
