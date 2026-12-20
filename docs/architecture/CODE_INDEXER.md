# Code Indexer Engine Architecture

> **Status:** Phase 0 — Architectural Blueprint (Not yet implemented)

The `code-indexer` engine (`engines/code-indexer`) transforms raw repository source files into normalized syntactic structures and resolved semantic symbols. Its initial target language is **Java**, with an extensible parser/indexer interface for future languages (TypeScript, Python, Go).

---

## 1. Syntactic vs. Semantic Information

Quill explicitly separates **syntactic** analysis from **semantic** analysis because each serves a distinct purpose and has different failure/performance profiles:

| Dimension | Syntactic Analysis (Tree-sitter Java) | Semantic Analysis (SCIP Java) |
| :--- | :--- | :--- |
| **Mechanism** | Concrete Syntax Tree (CST) parsing per file | Compiler-backed SemanticDB + SCIP Protobuf emission |
| **Build Requirement** | None — works on partial or uncompilable code | Requires project build metadata (Maven / Gradle) |
| **Speed** | Milliseconds per file | Seconds to minutes for full project |
| **Extracts** | Class/method boundaries, signatures, line ranges, annotations, raw imports, AST-aware chunks | Fully qualified symbol IDs, resolved types, method overrides, cross-file call & reference targets |
| **Failure Mode** | Resilient to syntax errors (error recovery) | May fail if dependencies are missing or build is broken |

When SCIP indexing succeeds, semantic symbols enrich syntactic declarations. If SCIP fails on a repository or sub-module, Tree-sitter still provides structural chunking and intra-file symbol boundaries.

---

## 2. Tree-sitter Java Parsing
- Parses each `.java` file into a Tree-sitter CST.
- Extracts:
  - Package declarations and `import` statements.
  - Class, interface, enum, and record definitions (`start_line`, `end_line`, visibility, annotations).
  - Method and constructor definitions (name, parameter types, return type, modifiers, line span).
  - Test classification heuristics (`src/test/`, `@Test`, `@ParameterizedTest`, JUnit/TestNG imports).
- Produces AST-aligned boundaries consumed by `hybrid-retrieval` for semantic code chunking.

---

## 3. SCIP Java Integration
- Invokes `scip-java` inside the sandboxed worker workspace to produce an `index.scip` Protobuf file.
- Parses SCIP `Document` and `Occurrence` records:
  - **Definitions** (`SymbolRole.Definition`): Maps each `scip_symbol` string (e.g., `maven com.example/OrderService#createOrder().`) to its exact file and line/column range.
  - **References** (`SymbolRole.ReadAccess` / `WriteAccess` / call sites): Emits `symbol_references` linking the enclosing caller symbol to the target symbol.
  - **Relationships** (`is_implementation`, `is_type_definition`): Captures inheritance and interface implementation links.

---

## 4. Symbol Extraction & Cross-File Resolution
1. **Intra-file pass (Tree-sitter):** Creates `Symbol` candidates with exact line spans (`start_line`, `end_line`) and signatures.
2. **Cross-file pass (SCIP):** Matches SCIP definition positions to Tree-sitter symbol spans, attaching the canonical `scip_symbol` and `qualified_name`.
3. **Reference resolution:** Resolves method calls, field accesses, and type references across files into `SymbolReference(source_file_id, source_symbol_id, target_symbol_id, reference_kind, line_number)`.

---

## 5. Incremental Indexing
- On repository updates or PR `synchronize` events:
  1. Compute changed files (`ADDED`, `MODIFIED`, `DELETED`) via Git diff and `files.content_hash`.
  2. Delete stale `files`, `symbols`, and `symbol_references` for removed/modified files.
  3. Re-run Tree-sitter on modified/added files only.
  4. Run incremental SCIP indexing (or scoped module re-indexing) for affected compilation units and update downstream `symbol_references`.
