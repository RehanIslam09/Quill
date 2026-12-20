# Quill Frontend (`apps/frontend`)

> **Status:** Phase 0 — Foundation & Architecture (Not yet implemented)

## Responsibility

The web dashboard provides an interactive developer interface for inspecting pull request impact, dependency graphs, and AI-assisted review findings. It will be responsible for:

- Visualizing repository dependency graphs and PR blast-radius subgraphs using React Flow.
- Displaying evidence-backed review findings, severity classifications, and test recommendations.
- Showing repository indexing status, job progress, and model telemetry.

## Planned Stack

- React 19 + TypeScript
- Vite + Tailwind CSS v4 + shadcn/ui
- React Flow (`@xyflow/react` v12+)
- TanStack Query, Zustand, React Router
- Vitest, React Testing Library, Playwright

## Related Documentation

- [System Overview](../../docs/architecture/SYSTEM_OVERVIEW.md)
- [Engine Boundaries](../../docs/architecture/ENGINE_BOUNDARIES.md)
