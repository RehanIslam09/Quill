# Development Guidelines

> **Status:** Phase 0 — Standards & Conventions

These guidelines establish the engineering standards for all code, tests, and documentation contributed to Quill.

---

## 1. Architectural Principles
- **Clean Architecture & Dependency Inversion:** Domain logic in `engines/*` must depend on interfaces (ports), not concrete infrastructure (PostgreSQL, Redis, HTTP clients, or specific LLM SDKs).
- **SOLID & Modularity:** Keep classes and functions focused on a single responsibility with shallow nesting and early returns.
- **Avoid Unnecessary Abstraction:** Do not introduce generic frameworks, factories, or layers unless there is a concrete, immediate need (e.g., provider-independent AI/embedding adapters are justified; wrapping simple DTOs in redundant interfaces is not).
- **No Fake Implementations:** Never commit placeholder or stub code in production paths that pretends to implement unfinished functionality. Unimplemented features must either remain out of the codebase until their milestone or fail explicitly with clear `UnsupportedOperationException` / tracked TODOs during active feature branches.

---

## 2. Naming & Package Conventions

### Backend & Engines (Java 21 / Maven)
- **Root Group ID:** `dev.quill` (or `io.quill` — finalized in Phase 1 POM setup).
- **Package Structure:**
  - `dev.quill.backend.<feature>` (controllers, DTOs, security, webhook handlers)
  - `dev.quill.workers.<job>` (queue consumers, sandbox runners)
  - `dev.quill.engine.indexer.*`
  - `dev.quill.engine.graph.*`
  - `dev.quill.engine.retrieval.*`
  - `dev.quill.engine.review.*`
- **Naming:** `PascalCase` for classes/interfaces/records, `camelCase` for methods/variables, `SCREAMING_SNAKE_CASE` for constants. Avoid `Impl` suffixes where a descriptive implementation name works better (e.g., `PostgresDependencyGraphStore`, `OpenAiReasoningClient`).

### Frontend (React 19 / TypeScript)
- **Components:** `PascalCase.tsx` (e.g., `BlastRadiusGraph.tsx`).
- **Hooks & Utilities:** `camelCase.ts` (e.g., `usePullRequestImpact.ts`).
- **Feature-first organization:** Group components, hooks, and API queries by domain feature under `src/features/`.

---

## 3. Git Workflow, Branching & Commits
- **Branch Naming:**
  - `feat/<short-description>` (e.g., `feat/scip-java-parser`)
  - `fix/<short-description>` (e.g., `fix/webhook-hmac-validation`)
  - `docs/<short-description>`
  - `chore/<short-description>`
  - `refactor/<short-description>`
- **Commit Messages (Conventional Commits):**
  - `<type>(<scope>): <imperative summary>`
  - Types: `feat`, `fix`, `docs`, `chore`, `refactor`, `test`, `ci`, `perf`.
  - Examples:
    - `docs(architecture): add initial conceptual schema`
    - `feat(code-indexer): extract Java method spans via Tree-sitter`
- **Pull Requests:**
  - Keep PRs focused on a single cohesive change.
  - Include a clear summary, motivation, architectural impact (if any), and verification evidence (test commands run).
  - Update relevant `docs/` if behavior or contracts change.

---

## 4. Code Formatting & Linting
- **Java:** Enforce consistent formatting via Spotless / Google Java Format (configured in Phase 1 Maven setup).
- **TypeScript / React:** Enforce Prettier + ESLint with strict TypeScript (`"strict": true`).
- **YAML / Markdown:** 2-space indentation for YAML; clean GitHub Flavored Markdown with valid Mermaid blocks.

---

## 5. Testing Standards

### Unit Testing
- **Java:** JUnit 5 + Mockito. Test domain logic, edge cases, and failure paths in isolation without database or network dependencies.
- **Frontend:** Vitest + React Testing Library. Test component behavior and state transitions, not implementation details.
- **Naming:** Descriptive test names (e.g., `shouldRejectWebhookWithInvalidSignature`).

### Integration & E2E Testing
- **Backend / Engines:** JUnit 5 + **Testcontainers** (real PostgreSQL with `pgvector` and Redis containers). Never mock SQL/vector queries when testing persistence or graph traversal.
- **Frontend / Full-Stack:** **Playwright** for critical user journeys under `tests/e2e/`.
- **Determinism:** Tests must be repeatable, isolated, and free of reliance on live external AI APIs (use recorded fixtures or mock HTTP servers in CI).

---

## 6. Error Handling & Logging
- **Error Handling:**
  - Use explicit domain exceptions mapped to structured RFC 7807 `ProblemDetail` responses in the REST API.
  - Never swallow exceptions silently. Distinguish transient (retryable) failures from permanent failures in workers.
- **Logging:**
  - Structured JSON logging in production; human-readable console logs in local development.
  - Include correlation IDs (`reviewJobId`, `repositoryId`, `deliveryId`) in MDC/structured fields.
  - **Never** log secrets, tokens, private keys, or full raw source files.

---

## 7. Environment Variable Management
- All configuration secrets and environment-specific settings are injected via environment variables documented in `.env.example`.
- Local `.env` files are gitignored and must never be committed.
- Validate required configuration at startup (fail fast on missing critical credentials in non-test profiles).

---

## 8. Documentation Standards
- Keep `docs/architecture/` synchronized with actual system behavior.
- Significant architectural trade-offs must be recorded as an Architecture Decision Record (ADR) in `docs/engineering-decisions/`.
- Do not document unimplemented features as if they already exist; clearly mark planned vs. implemented behavior.
