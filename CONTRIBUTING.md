# Contributing to Quill

Thank you for your interest in contributing to **Quill**.

> **Current Phase:** Phase 0 — Foundation and Architecture.
> Application features and runtime code are not yet implemented. Contributions during this phase focus on architecture, documentation, benchmarks, and planning.

---

## Before You Contribute

1. Read the root [README.md](README.md) to understand Quill's vision and current phase.
2. Review the [Development Guidelines](docs/development/DEVELOPMENT_GUIDELINES.md) for naming, branching, commit, testing, and code quality standards.
3. Read the [Reference Repository Policy](reference/README.md) — **never copy third-party code into Quill without a formal license and security audit.**

---

## Workflow

1. **Create a branch** from `main` using the standard prefix:
   - `feat/<topic>`, `fix/<topic>`, `docs/<topic>`, `chore/<topic>`, `refactor/<topic>`
2. **Make focused, well-tested changes.**
   - Ensure all unit and integration tests pass before opening a PR (once build tooling is initialized in Phase 1+).
   - Update relevant architecture or API docs when changing contracts or behavior.
3. **Follow Conventional Commits:**
   - Example: `feat(dependency-graph): add reverse-dependency BFS traversal`
4. **Open a Pull Request:**
   - Describe *what* changed, *why* it changed, and *how* it was verified.
   - Link any related issues or Architecture Decision Records (ADRs).

---

## Security & Secrets

- Never commit `.env` files, API keys, GitHub App private keys, or credentials.
- If you discover a security issue, report it responsibly rather than opening a public issue with exploit details.
