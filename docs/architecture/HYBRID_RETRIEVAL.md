# Hybrid Retrieval Engine Architecture

> **Status:** Phase 0 — Architectural Blueprint (Not yet implemented)

The `hybrid-retrieval` engine (`engines/hybrid-retrieval`) retrieves the most relevant code and test context for a pull request by combining semantic vector search, exact lexical search, and structural graph expansion.

---

## 1. AST-Aware Code Chunking
- Naive fixed-line or character-window chunking splits methods mid-statement and loses semantic boundaries.
- Quill uses Tree-sitter AST boundaries from `code-indexer` to produce **AST-aware chunks**:
  - Each method, constructor, or small class forms a self-contained `code_chunk`.
  - Large classes are split at method boundaries while prepending a lightweight **class header** (package, imports, class signature, fields) so each chunk retains type context.
  - Each chunk stores `content_hash` (SHA-256), `token_count`, `start_line`, `end_line`, and `symbol_id`.

---

## 2. Embedding & Storage
- Provider-independent `EmbeddingClient` interface supports OpenAI, local/self-hosted models, or other providers configured via `EMBEDDING_PROVIDER`.
- Content-hash deduplication avoids re-embedding unchanged chunks across commits.
- Embeddings are stored in `code_embeddings` (`pgvector` `VECTOR` column) with an HNSW cosine-similarity index (`vector_cosine_ops`).

---

## 3. Multi-Signal Retrieval Pipeline

When retrieving context for a PR, `hybrid-retrieval` executes three complementary signals in parallel:

1. **Vector Similarity Search (`pgvector`):**
   - Embeds query representations (PR diff hunks + modified symbol signatures) and retrieves top-$N$ nearest chunks by cosine similarity.
2. **Full-Text Lexical Search (PostgreSQL `tsvector` / GIN):**
   - Matches exact symbol identifiers, exception types, annotation names, and configuration keys that dense embeddings often blur.
3. **Graph Expansion (`dependency-graph`):**
   - Pulls `code_chunks` corresponding to 1-to-2 hop blast-radius neighbors (interface contracts, callers, overridden methods, and related test classes).

---

## 4. Reciprocal Rank Fusion (RRF) & Context Ranking
- Results from the three signals are merged using **Reciprocal Rank Fusion**:
  $$\text{RRF}(d) = \sum_{r \in R} \frac{w_r}{k + \text{rank}_r(d)}$$
  where $k = 60$ (standard smoothing constant) and $w_r$ allows tuning signal weights (e.g., boosting graph-verified callers and tests).
- Deduplicates overlapping chunks by `(file_id, start_line, end_line)`.

---

## 5. Token-Budget Management
- Respects `AI_MAX_TOKENS_PER_REVIEW` by reserving fixed allocations for:
  1. System instructions & output schema.
  2. The PR diff itself.
  3. Deterministic guardrail findings & blast-radius summary.
  4. Retrieved `code_chunks` packed greedily in RRF-score order until the remaining token budget is filled.
