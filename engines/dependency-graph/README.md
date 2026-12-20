# Dependency Graph Engine (`engines/dependency-graph`)

> **Status:** Phase 0 — Foundation & Architecture (Not yet implemented)

## Responsibility

Constructs, persists, and traverses the repository's directed dependency graph.

- Models nodes (modules, files, classes, interfaces, methods) and typed edges (calls, extends, implements, imports, tests).
- Performs reverse-dependency traversal from changed symbols to compute the pull request blast radius.
- Persists graph structures in PostgreSQL relational tables for transactional consistency and queryability.

## Design Specification

See [Dependency Graph Architecture](../../docs/architecture/DEPENDENCY_GRAPH.md).
