# Review Engine (`engines/review-engine`)

> **Status:** Phase 0 — Foundation & Architecture (Not yet implemented)

## Responsibility

Orchestrates pull request analysis, deterministic guardrails, AI reasoning, and evidence-backed review generation.

- Parses Git diffs and maps hunks to changed symbols.
- Queries the Dependency Graph and Hybrid Retrieval engines for blast-radius and semantic context.
- Runs deterministic static/architectural checks before invoking LLM reasoning.
- Validates AI-generated findings against source evidence, assigns severity levels, and recommends relevant or missing tests.

## Design Specification

See [Review Engine Architecture](../../docs/architecture/REVIEW_ENGINE.md).
