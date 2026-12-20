# Initial Conceptual Database Schema

> **Status:** Phase 0 — Conceptual Design (No migrations created yet)

Quill uses **PostgreSQL** with the **`pgvector`** extension as its unified persistence layer for relational metadata, dependency graph edges, full-text search (`tsvector`), and vector embeddings. Using PostgreSQL relational tables for the dependency graph initially avoids operating a separate graph database (e.g., Neo4j) while preserving ACID transactions across indexing, graph updates, and review findings.

---

## Entity-Relationship Overview

```mermaid
erDiagram
    repositories ||--o{ repository_versions : has
    repositories ||--o{ pull_requests : receives
    repository_versions ||--o{ files : contains
    files ||--o{ symbols : defines
    symbols ||--o{ symbol_references : referenced_in
    symbols ||--o{ dependency_edges : source_of
    symbols ||--o{ dependency_edges : target_of
    files ||--o{ code_chunks : splits_into
    code_chunks ||--|| code_embeddings : embeds_as
    pull_requests ||--o{ pull_request_files : modifies
    pull_requests ||--o{ review_jobs : triggers
    pull_requests ||--o{ impact_analysis : produces
    pull_requests ||--o{ review_findings : receives
    review_jobs ||--o{ model_usage : records
```

---

## Entity Specifications

### 1. `repositories`
- **Purpose:** Stores onboarded GitHub repositories and their configuration.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `github_repo_id` (`BIGINT`, unique), `installation_id` (`BIGINT`), `owner` (`VARCHAR`), `name` (`VARCHAR`), `full_name` (`VARCHAR`, unique), `default_branch` (`VARCHAR`), `primary_language` (`VARCHAR`), `status` (`VARCHAR`: `ACTIVE`, `PAUSED`, `ERROR`), `created_at`, `updated_at`.
- **Foreign Keys:** None (root tenant-scoped entity).
- **Indexing Strategy:** Unique index on `github_repo_id`; index on `installation_id` and `full_name`.
- **Relationships:** One-to-many with `repository_versions` and `pull_requests`.

### 2. `repository_versions`
- **Purpose:** Snapshots a specific indexed commit SHA of a repository, enabling incremental indexing and isolation between baseline branches and PR heads.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `repository_id` (`UUID`), `commit_sha` (`VARCHAR(40)`), `branch_name` (`VARCHAR`), `index_status` (`VARCHAR`: `PENDING`, `INDEXING`, `READY`, `FAILED`), `indexed_at` (`TIMESTAMPTZ`), `created_at`.
- **Foreign Keys:** `repository_id` → `repositories(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Unique composite index on `(repository_id, commit_sha)`; index on `(repository_id, index_status)`.
- **Relationships:** Belongs to `repositories`; one-to-many with `files`.

### 3. `files`
- **Purpose:** Represents source files tracked within a `repository_version`.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `repository_version_id` (`UUID`), `file_path` (`TEXT`), `language` (`VARCHAR`), `content_hash` (`VARCHAR(64)`), `line_count` (`INTEGER`), `is_test` (`BOOLEAN`), `created_at`.
- **Foreign Keys:** `repository_version_id` → `repository_versions(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Unique composite index on `(repository_version_id, file_path)`; index on `content_hash` for incremental diff checks.
- **Relationships:** Belongs to `repository_versions`; one-to-many with `symbols` and `code_chunks`.

### 4. `symbols`
- **Purpose:** Stores extracted code symbols (classes, interfaces, methods, fields, enums) with both syntactic locations and SCIP semantic identifiers.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `file_id` (`UUID`), `repository_version_id` (`UUID`), `scip_symbol` (`TEXT`), `qualified_name` (`TEXT`), `simple_name` (`VARCHAR`), `kind` (`VARCHAR`: `CLASS`, `INTERFACE`, `METHOD`, `FIELD`, `ENUM`), `visibility` (`VARCHAR`), `signature` (`TEXT`), `start_line` (`INTEGER`), `end_line` (`INTEGER`), `is_test` (`BOOLEAN`).
- **Foreign Keys:** `file_id` → `files(id)` (`ON DELETE CASCADE`), `repository_version_id` → `repository_versions(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Index on `(repository_version_id, scip_symbol)`; B-tree index on `(repository_version_id, qualified_name)`; index on `file_id` and `(file_id, start_line, end_line)` for diff-hunk mapping.
- **Relationships:** Belongs to `files` and `repository_versions`; referenced by `symbol_references` and `dependency_edges`.

### 5. `symbol_references`
- **Purpose:** Records exact cross-file usage sites where one file/symbol references a target symbol.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `repository_version_id` (`UUID`), `source_file_id` (`UUID`), `source_symbol_id` (`UUID`, nullable), `target_symbol_id` (`UUID`), `reference_kind` (`VARCHAR`: `CALL`, `TYPE_REF`, `IMPORT`, `INHERITANCE`), `line_number` (`INTEGER`), `column_number` (`INTEGER`).
- **Foreign Keys:** `repository_version_id` → `repository_versions(id)` (`ON DELETE CASCADE`), `source_file_id` → `files(id)` (`ON DELETE CASCADE`), `source_symbol_id` → `symbols(id)` (`ON DELETE SET NULL`), `target_symbol_id` → `symbols(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Composite index on `(repository_version_id, target_symbol_id)` for fast "find all usages"; index on `source_file_id`.
- **Relationships:** Connects `files` and `symbols`.

### 6. `dependency_edges`
- **Purpose:** Persists the directed dependency graph between symbols (and modules) for fast multi-hop blast-radius traversal.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `repository_version_id` (`UUID`), `source_symbol_id` (`UUID`), `target_symbol_id` (`UUID`), `edge_type` (`VARCHAR`: `CALLS`, `EXTENDS`, `IMPLEMENTS`, `IMPORTS`, `TESTS`, `DEPENDS_ON`), `weight` (`REAL`), `created_at`.
- **Foreign Keys:** `repository_version_id` → `repository_versions(id)` (`ON DELETE CASCADE`), `source_symbol_id` → `symbols(id)` (`ON DELETE CASCADE`), `target_symbol_id` → `symbols(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Unique composite index on `(repository_version_id, source_symbol_id, target_symbol_id, edge_type)`; covering index on `(target_symbol_id, edge_type)` for reverse-dependency BFS/recursive CTEs.
- **Relationships:** Self-referential directed edges between `symbols`.

### 7. `code_chunks`
- **Purpose:** Stores AST-aware source code segments used for hybrid retrieval (both vector and full-text search).
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `file_id` (`UUID`), `symbol_id` (`UUID`, nullable), `repository_version_id` (`UUID`), `chunk_index` (`INTEGER`), `content` (`TEXT`), `content_hash` (`VARCHAR(64)`), `token_count` (`INTEGER`), `start_line` (`INTEGER`), `end_line` (`INTEGER`), `search_vector` (`TSVECTOR`).
- **Foreign Keys:** `file_id` → `files(id)` (`ON DELETE CASCADE`), `symbol_id` → `symbols(id)` (`ON DELETE SET NULL`), `repository_version_id` → `repository_versions(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** GIN index on `search_vector` for PostgreSQL full-text search; index on `content_hash` for embedding deduplication; index on `(repository_version_id, symbol_id)`.
- **Relationships:** Belongs to `files` (and optionally `symbols`); one-to-one with `code_embeddings`.

### 8. `code_embeddings`
- **Purpose:** Stores dense vector representations of `code_chunks` using `pgvector`.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `chunk_id` (`UUID`, unique), `repository_version_id` (`UUID`), `embedding_model` (`VARCHAR`), `embedding` (`VECTOR(1536)` — dimension configurable per model), `created_at`.
- **Foreign Keys:** `chunk_id` → `code_chunks(id)` (`ON DELETE CASCADE`), `repository_version_id` → `repository_versions(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** HNSW index (`vector_cosine_ops`) on `embedding` for approximate nearest-neighbor similarity search; index on `repository_version_id`.
- **Relationships:** One-to-one with `code_chunks`.

### 9. `pull_requests`
- **Purpose:** Tracks GitHub pull requests submitted for analysis.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `repository_id` (`UUID`), `github_pr_number` (`INTEGER`), `title` (`TEXT`), `author` (`VARCHAR`), `base_branch` (`VARCHAR`), `head_branch` (`VARCHAR`), `base_sha` (`VARCHAR(40)`), `head_sha` (`VARCHAR(40)`), `state` (`VARCHAR`: `OPEN`, `CLOSED`, `MERGED`), `created_at`, `updated_at`.
- **Foreign Keys:** `repository_id` → `repositories(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Unique composite index on `(repository_id, github_pr_number)`.
- **Relationships:** Belongs to `repositories`; one-to-many with `pull_request_files`, `review_jobs`, `impact_analysis`, `review_findings`.

### 10. `pull_request_files`
- **Purpose:** Records the files modified, added, or deleted in a pull request along with diff metadata.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `pull_request_id` (`UUID`), `file_path` (`TEXT`), `change_type` (`VARCHAR`: `ADDED`, `MODIFIED`, `DELETED`, `RENAMED`), `additions` (`INTEGER`), `deletions` (`INTEGER`), `patch` (`TEXT`).
- **Foreign Keys:** `pull_request_id` → `pull_requests(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Index on `pull_request_id`.
- **Relationships:** Belongs to `pull_requests`.

### 11. `impact_analysis`
- **Purpose:** Persists computed blast-radius results for a pull request at a specific `head_sha`.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `pull_request_id` (`UUID`), `review_job_id` (`UUID`), `commit_sha` (`VARCHAR(40)`), `changed_symbols_count` (`INTEGER`), `impacted_symbols_count` (`INTEGER`), `impacted_tests_count` (`INTEGER`), `blast_radius_score` (`REAL`), `graph_payload` (`JSONB` — serialized subgraph for React Flow), `created_at`.
- **Foreign Keys:** `pull_request_id` → `pull_requests(id)` (`ON DELETE CASCADE`), `review_job_id` → `review_jobs(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Index on `(pull_request_id, commit_sha)`.
- **Relationships:** Belongs to `pull_requests` and `review_jobs`.

### 12. `review_findings`
- **Purpose:** Stores deterministic and AI-generated review comments, severity levels, and test recommendations.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `pull_request_id` (`UUID`), `review_job_id` (`UUID`), `source` (`VARCHAR`: `DETERMINISTIC`, `AI_REASONING`), `severity` (`VARCHAR`: `CRITICAL`, `HIGH`, `MEDIUM`, `LOW`, `INFO`), `category` (`VARCHAR`: `BUG`, `REGRESSION`, `BREAKING_CHANGE`, `TEST_COVERAGE`, `ARCHITECTURE`), `file_path` (`TEXT`), `start_line` (`INTEGER`), `end_line` (`INTEGER`), `title` (`TEXT`), `body` (`TEXT`), `evidence` (`JSONB`), `published_to_github` (`BOOLEAN`), `created_at`.
- **Foreign Keys:** `pull_request_id` → `pull_requests(id)` (`ON DELETE CASCADE`), `review_job_id` → `review_jobs(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Index on `(pull_request_id, review_job_id)`; index on `severity`.
- **Relationships:** Belongs to `pull_requests` and `review_jobs`.

### 13. `review_jobs`
- **Purpose:** Tracks asynchronous job execution state, retries, and error diagnostics for both repository indexing and PR reviews.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `repository_id` (`UUID`), `pull_request_id` (`UUID`, nullable), `job_type` (`VARCHAR`: `INDEX_REPOSITORY`, `ANALYZE_PR`), `status` (`VARCHAR`: `PENDING`, `RUNNING`, `COMPLETED`, `FAILED`, `CANCELLED`), `delivery_id` (`VARCHAR`, unique nullable), `attempt_count` (`INTEGER`), `error_message` (`TEXT`), `started_at`, `completed_at`, `created_at`.
- **Foreign Keys:** `repository_id` → `repositories(id)` (`ON DELETE CASCADE`), `pull_request_id` → `pull_requests(id)` (`ON DELETE SET NULL`).
- **Indexing Strategy:** Index on `(status, created_at)`; unique index on `delivery_id` for webhook idempotency; index on `(repository_id, pull_request_id)`.
- **Relationships:** Belongs to `repositories` and optionally `pull_requests`; one-to-many with `model_usage`.

### 14. `model_usage`
- **Purpose:** Records LLM and embedding provider telemetry for cost tracking, latency monitoring, and evaluation.
- **Primary Key:** `id` (`UUID`)
- **Important Columns:** `review_job_id` (`UUID`), `provider` (`VARCHAR`), `model_name` (`VARCHAR`), `operation` (`VARCHAR`: `EMBEDDING`, `REVIEW_REASONING`), `prompt_tokens` (`INTEGER`), `completion_tokens` (`INTEGER`), `total_tokens` (`INTEGER`), `latency_ms` (`INTEGER`), `estimated_cost_usd` (`NUMERIC(10, 6)`), `created_at`.
- **Foreign Keys:** `review_job_id` → `review_jobs(id)` (`ON DELETE CASCADE`).
- **Indexing Strategy:** Index on `review_job_id`; index on `(provider, model_name, created_at)` for telemetry aggregation.
- **Relationships:** Belongs to `review_jobs`.
