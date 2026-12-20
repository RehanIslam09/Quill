# Dependency Graph Engine Architecture

> **Status:** Phase 0 — Architectural Blueprint (Not yet implemented)

The `dependency-graph` engine (`engines/dependency-graph`) models structural relationships across a codebase as a directed graph and computes the **blast radius** of pull request modifications.

---

## 1. Directed Graph Representation

The graph $G = (V, E)$ is scoped to a `repository_version_id`:

- **Nodes ($V$):** Indexed `symbols` (modules/packages, classes, interfaces, enums, methods). Each node carries metadata: `kind`, `file_path`, `qualified_name`, `visibility`, and `is_test`.
- **Directed Edges ($E$):** Typed relationships (`dependency_edges`) from a dependent `source_symbol_id` to a target `target_symbol_id`:
  - `CALLS`: Method $A$ invokes Method $B$.
  - `EXTENDS`: Class $A$ extends Class $B$.
  - `IMPLEMENTS`: Class $A$ implements Interface $B$.
  - `IMPORTS`: File/Class $A$ imports Type $B$.
  - `TESTS`: Test class/method $A$ exercises production symbol $B$.
  - `DEPENDS_ON`: Module/package-level dependency.

```mermaid
flowchart LR
    TC["OrderControllerTest (TEST)"] -->|"TESTS"| C["OrderController.create()"]
    C -->|"CALLS"| S["OrderService.placeOrder()"]
    S -->|"CALLS"| R["OrderRepository.save()"]
    SI["OrderServiceImpl"] -->|"IMPLEMENTS"| S_IF["OrderService (INTERFACE)"]
```

---

## 2. Graph Persistence
- Persisted in PostgreSQL (`symbols` and `dependency_edges` tables) rather than an external graph database in Phase 1.
- Covering indexes on `(target_symbol_id, edge_type)` and `(source_symbol_id, edge_type)` enable fast single-hop and bounded multi-hop traversals via PostgreSQL recursive CTEs or in-memory adjacency loading for a repository version.

---

## 3. Reverse Dependency Traversal & Blast-Radius Analysis

Given a set of modified symbols $S_{\text{changed}}$ from a pull request:

1. **Direct Impact (Hop 1):** Query all incoming edges (`target_symbol_id IN S_changed`) to find immediate callers, subclasses, implementations, and tests.
2. **Transitive Impact (Hops $2 \dots k$):** Perform bounded Breadth-First Search (BFS) over reverse edges (configurable max depth, e.g., $k = 3$ or $4$) with cycle detection (`visited` set).
3. **Edge Weighting & Decay:** Assign higher impact scores to `CALLS`, `EXTENDS`, and `IMPLEMENTS` edges than `IMPORTS`, and apply distance decay across hops.
4. **Test Discovery:** Collect all `TESTS`-edge neighbors (and `src/test/` callers) reachable from $S_{\text{changed}}$ to identify existing tests that cover the change—and flag modified public symbols with **zero** incoming `TESTS` edges.
5. **Subgraph Serialization:** Export the pruned impact subgraph (nodes + edges + hop distance) as JSON for `impact_analysis.graph_payload`, ready for React Flow rendering in the dashboard.
