# Hybrid Retrieval Engine (`engines/hybrid-retrieval`)

> **Status:** Phase 0 — Foundation & Architecture (Not yet implemented)

## Responsibility

Retrieves the most relevant architectural, semantic, and test context for a pull request within a strict token budget.

- Performs AST-aware code chunking and provider-independent embedding generation.
- Combines pgvector cosine similarity search, PostgreSQL full-text search (or Lucene), and dependency-graph neighborhood expansion.
- Merges ranked lists using Reciprocal Rank Fusion (RRF) and packs context within model token budgets.

## Design Specification

See [Hybrid Retrieval Architecture](../../docs/architecture/HYBRID_RETRIEVAL.md).
