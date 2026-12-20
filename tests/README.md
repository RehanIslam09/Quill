# Cross-Cutting Tests (`tests/`)

> **Status:** Phase 0 — Foundation & Architecture

## Responsibility

Contains system-level test suites that span multiple apps and engines (unit tests live alongside each app/engine):

- `integration/`: Multi-component tests (e.g., backend + PostgreSQL/pgvector + Redis via Testcontainers).
- `e2e/`: End-to-end tests exercising the full pipeline and UI via Playwright.
- `performance/`: Load, ingestion throughput, and graph-traversal latency benchmarks.
