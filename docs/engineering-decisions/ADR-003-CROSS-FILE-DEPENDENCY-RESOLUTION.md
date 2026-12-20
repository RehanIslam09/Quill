# ADR-003: Cross-File Dependency Extraction and Resolution Strategy

- **Status:** Proposed (Phase 2E.0)
- **Date:** 2026-12-16
- **Related Documents:**
  - [PHASE_2E_ARCHITECTURE_PLAN.md](../architecture/PHASE_2E_ARCHITECTURE_PLAN.md)
  - [ADR-002-DATABASE-SCHEMA-STRATEGY.md](./ADR-002-DATABASE-SCHEMA-STRATEGY.md)

---

## Context

Phase 2D established persistent, version-scoped semantic symbol declarations in PostgreSQL (`symbols` table, Flyway `V2` + `V6`). Phase 2E must connect those symbols into a versioned repository dependency graph (`dependency_edges`) that supports blast-radius analysis and evidence-backed PR reviews.

The existing `dependency_edges` table (`V2`) enforces:
- `target_symbol_id UUID NOT NULL` referencing `symbols(id, repository_version_id)`
- `uq_dependency_edges_unique (repository_version_id, source_symbol_id, target_symbol_id, edge_type)`
- `chk_dependency_edges_no_self_loop`

We must decide:
1. Which technology should extract and resolve cross-file Java references in Stage 1?
2. How should `UNRESOLVED`, `AMBIGUOUS`, and `EXTERNAL` references and per-occurrence source spans be represented without corrupting `symbols` or `dependency_edges`?

---

## Decisions

### 1. Staged Resolution: Tree-Sitter + Deterministic Symbol Index First, SCIP/Compiler Later

- **Stage 1 (Phase 2E.1–2E.4):** Extract reference candidates using Quill's existing `tree-sitter-java:0.23.5` parser in `engines/code-indexer`, and resolve them deterministically in `engines/dependency-graph` against the version-scoped PostgreSQL symbol index using Java package, import, enclosing-type, inheritance, and arity rules.
- **Stage 2 (Future Optional / Phase 2E.5+):** Optionally enrich unresolved/ambiguous references via sandboxed `scip-java` or compiler analysis, writing `SCIP`-provenance rows into the same tables.
- **Rationale:** Stage 1 requires zero Maven/Gradle build execution, avoids executing untrusted repository build scripts in worker containers, works on incomplete/uncompilable PR diffs, and delivers deterministic results.

### 2. Separate `symbol_references` Ledger (`V7`) from Deduplicated `dependency_edges` (`V2`)

- **Do not** create synthetic `symbols` rows for JDK or third-party external libraries.
- **Do not** emit `dependency_edges` rows for `AMBIGUOUS` or `UNRESOLVED` references (fail-closed over false-positive edges).
- Propose a `V7` `symbol_references` table to persist every extracted reference site with:
  - Exact source location (`source_file_id`, `start_line`, `end_line`, `start_byte`, `end_byte`)
  - Explicit `resolution_status` (`RESOLVED`, `UNRESOLVED`, `AMBIGUOUS`, `EXTERNAL`, `UNSUPPORTED`)
  - `resolution_method`, `candidate_symbol_ids`, and `external_fqn`
  - `target_symbol_id` with `ON DELETE SET NULL` so cross-file invalidation triggers re-resolution when target symbols are replaced.
- `dependency_edges` remains the deduplicated internal `RESOLVED` graph used for recursive CTE blast-radius traversal.

### 3. Preserve Engine Module Boundaries

- `engines/code-indexer` extracts syntactic `ExtractedFileReferences` without Spring or database dependencies.
- `engines/dependency-graph` performs pure-Java deterministic resolution and graph traversal contracts without Spring dependencies.
- `apps/workers` orchestrates persistence and cross-file re-resolution transactions.

---

## Consequences

- **Positive:** Every graph edge is traceable to exact source spans and an explainable resolution method; no false edges from heuristic guessing; clean upgrade path to SCIP.
- **Negative / Trade-offs:** Local variable type inference (`var`), chained method calls (`a.b().c()`), and same-arity overloads remain `UNRESOLVED` or `AMBIGUOUS` in Stage 1 until Stage 2 compiler/SCIP enrichment is added.
- **Migration Impact:** Requires a single additive Flyway migration (`V7`) in Phase 2E.3; existing `V1`–`V6` tables and constraints remain intact.
