# Review Engine Architecture

> **Status:** Phase 0 — Architectural Blueprint (Not yet implemented)

The `review-engine` (`engines/review-engine`) is the decision-making orchestrator that turns raw PR diffs, dependency blast-radius data, and retrieved context into validated, evidence-backed review comments and test recommendations.

---

## 1. Git Diff Processing & Changed-Symbol Identification
- Parses unified diffs (`pull_request_files.patch`) into structured hunks (`file_path`, `old_range`, `new_range`, added/removed lines).
- Intersects modified line ranges with `symbols` (`start_line..end_line`) to pinpoint the exact **changed symbols** (methods, classes, fields) rather than treating the diff as unstructured text.

---

## 2. Graph Impact & Context Retrieval
- Queries `dependency-graph` with the set of changed symbols to obtain:
  - Transitive callers and implementations (`BlastRadiusResult`).
  - Existing test coverage linked via `TESTS` edges.
- Queries `hybrid-retrieval` to assemble the top-ranked callers, contracts, and test snippets within the configured token budget.

---

## 3. Deterministic Guardrails (Pre-AI)
Before invoking any LLM, `review-engine` runs fast, zero-hallucination deterministic checks:
- **Breaking Signature Detection:** Flags public method signature changes (parameter count/type or return type) that have un-updated callers in the PR diff.
- **Test Coverage Gap Detection:** Flags newly added or substantially modified public methods with zero incoming `TESTS` edges.
- **Architectural Boundary Violations:** Flags disallowed module/package dependencies (when configured).

Deterministic findings are emitted with `source = DETERMINISTIC` and are guaranteed to surface even if AI reasoning is unavailable.

---

## 4. AI Reasoning & Structured Outputs
- Constructs a delimited prompt containing:
  - PR metadata and diff hunks.
  - Blast-radius summary (impacted callers, interfaces, and modules).
  - Retrieved context chunks.
  - Deterministic findings (so the model does not duplicate them).
- Invokes `ReasoningModelClient` (provider-independent) requiring a **strict JSON structured output** matching Quill's `ReviewFinding` schema (`file_path`, `start_line`, `end_line`, `severity`, `category`, `title`, `body`, `evidence_symbols`, `recommended_tests`).

---

## 5. Evidence Validation Gate
Every AI-generated finding passes through a verification gate before persistence:
1. **Path & Line Verification:** Confirm `file_path` exists in the repository and `start_line..end_line` is within file bounds.
2. **Symbol Verification:** Confirm any cited symbol names exist in the indexed `symbols` table or diff.
3. **Deduplication:** Merge or drop findings that duplicate deterministic findings.
- Findings that fail verification are discarded and recorded in telemetry.

---

## 6. Severity Classification & Test Recommendations
- **Severity Levels:** `CRITICAL` (likely runtime bug, security flaw, or breaking contract), `HIGH` (regression risk or missing null/error handling), `MEDIUM` (edge-case or maintainability concern), `LOW` / `INFO`.
- **Test Recommendations:** Combines `dependency-graph` test discovery (existing tests that *must* be run) with AI-identified missing test scenarios (edge cases, boundary conditions, integration gaps).

---

## 7. Review Comment Generation
- Formats a concise **PR Summary Comment** (blast-radius metrics, affected modules, test checklist, and link to the Quill dashboard).
- Batches validated line-level findings into **GitHub Inline Review Comments** anchored to exact diff positions.
