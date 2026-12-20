# Code Indexer Engine (`engines/code-indexer`)

> **Status:** Phase 0 — Foundation & Architecture (Not yet implemented)

## Responsibility

Extracts syntactic and semantic code intelligence from target repositories (Java initially).

- **Syntactic parsing:** Tree-sitter Java for fast AST extraction, symbol boundaries, and AST-aware chunking.
- **Semantic indexing:** SCIP Java for cross-file symbol resolution, type definitions, and precise reference graphs.
- **Incremental indexing:** Content-hash and commit-diff tracking to re-index only changed files and impacted symbols.

## Design Specification

See [Code Indexer Architecture](../../docs/architecture/CODE_INDEXER.md).
