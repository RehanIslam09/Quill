# Maven Multi-Module Architecture

> **Status:** Phase 1B — Java Foundation

Quill uses a Maven multi-module build rooted at `dev.quill:quill-parent` (`pom.xml`), managed by `spring-boot-starter-parent:4.0.10` targeting **Java 21 LTS** (`--release 21`).

---

## Module Dependency Diagram

```mermaid
flowchart TD
    PARENT["quill-parent (POM Aggregator)"]
    BE["apps/backend (quill-backend)"]
    WK["apps/workers (quill-workers)"]
    RE["engines/review-engine (quill-review-engine)"]
    HR["engines/hybrid-retrieval (quill-hybrid-retrieval)"]
    DG["engines/dependency-graph (quill-dependency-graph)"]
    CI["engines/code-indexer (quill-code-indexer)"]

    BE --> CI
    BE --> DG
    BE --> HR
    BE --> RE

    WK --> CI
    WK --> DG
    WK --> HR
    WK --> RE

    RE --> DG
    RE --> HR
    HR --> DG
```

---

## Module Responsibilities & Boundaries

| Module | Artifact ID | Responsibility | Allowed Dependencies |
| :--- | :--- | :--- | :--- |
| **Root Aggregator** | `quill-parent` | Dependency management, Java 21 compiler flags, Surefire/Failsafe, Checkstyle. | Spring Boot 4.0.10 BOM |
| `apps/backend` | `quill-backend` | Spring Boot REST control plane, Security baseline, PostgreSQL/JPA + Redis connectivity, Actuator health. | `engines/*`, Spring Web/Security/JPA/Redis/Actuator |
| `apps/workers` | `quill-workers` | Non-web Spring Boot background worker foundation, Redis connectivity, Actuator health. | `engines/*`, Spring Data Redis, Actuator |
| `engines/code-indexer` | `quill-code-indexer` | Pure Java abstractions for syntactic (Tree-sitter) & semantic (SCIP) indexing. | Framework-light (SLF4J + test libs only) |
| `engines/dependency-graph` | `quill-dependency-graph` | Directed dependency edge models and blast-radius analysis contracts. | Framework-light (SLF4J + test libs only) |
| `engines/hybrid-retrieval` | `quill-hybrid-retrieval` | AST chunk models, retrieval queries, and hybrid retrieval contracts. | `quill-dependency-graph` |
| `engines/review-engine` | `quill-review-engine` | Review finding models and provider-independent AI reasoning contracts. | `quill-dependency-graph`, `quill-hybrid-retrieval` |

---

## Enforced Architectural Rules

1. **No upward dependencies:** Engine modules never depend on `apps/backend` or `apps/workers`.
2. **Application isolation:** `apps/backend` and `apps/workers` never depend on each other.
3. **Acyclic graph:** `code-indexer` and `dependency-graph` sit at the leaf of the dependency DAG.
4. **Framework-light engines:** Engines use pure Java 21 + SLF4J without Spring Boot runtime dependencies.
