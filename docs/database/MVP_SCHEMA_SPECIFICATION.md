# MVP Schema Specification (Final — Phase 1C.2)

> **Status:** Phase 1C.2 — Migration Readiness Audit (No Flyway migrations or JPA entities created yet)

Conventions: `UUID` primary keys (`gen_random_uuid()`), `TIMESTAMPTZ` timestamps, `CHECK` constraints for enums, composite `UNIQUE` + composite `FOREIGN KEY` constraints for cross-repository and cross-version isolation, and PostgreSQL 15+ `ON DELETE SET NULL (col)` for nullable composite FKs.

---

## 1. `users`
- `id` `UUID PRIMARY KEY`
- `github_user_id` `BIGINT NOT NULL UNIQUE`
- `github_login` `VARCHAR(255) NOT NULL`
- `email` `VARCHAR(320) NULL`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- `updated_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`

## 2. `github_installations`
- `id` `UUID PRIMARY KEY`
- `github_installation_id` `BIGINT NOT NULL UNIQUE`
- `installed_by_user_id` `UUID NULL REFERENCES users(id) ON DELETE SET NULL`
- `account_login` `VARCHAR(255) NOT NULL`
- `account_type` `VARCHAR(32) NOT NULL CHECK (account_type IN ('USER', 'ORGANIZATION'))`
- `status` `VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DELETED'))`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- `updated_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`

## 3. `repositories`
- `id` `UUID PRIMARY KEY`
- `installation_id` `UUID NOT NULL REFERENCES github_installations(id) ON DELETE RESTRICT`
- `github_repo_id` `BIGINT NOT NULL UNIQUE`
- `owner` `VARCHAR(255) NOT NULL`
- `name` `VARCHAR(255) NOT NULL`
- `full_name` `VARCHAR(512) NOT NULL UNIQUE`
- `default_branch` `VARCHAR(255) NOT NULL DEFAULT 'main'`
- `primary_language` `VARCHAR(64) NULL`
- `is_private` `BOOLEAN NOT NULL DEFAULT true`
- `status` `VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'ERROR', 'ARCHIVED', 'PENDING_DELETE'))`
- `marked_for_deletion_at` `TIMESTAMPTZ NULL`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- `updated_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Indexes:** `installation_id`, `(status, marked_for_deletion_at)` WHERE `marked_for_deletion_at IS NOT NULL`.

## 4. `repository_connections`
- `id` `UUID PRIMARY KEY`
- `user_id` `UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE`
- `repository_id` `UUID NOT NULL REFERENCES repositories(id) ON DELETE CASCADE`
- `role` `VARCHAR(32) NOT NULL CHECK (role IN ('OWNER', 'MAINTAINER', 'VIEWER'))`
- `verified_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:** `UNIQUE (user_id, repository_id)`
- **Indexes:** `repository_id`.

## 5. `repository_versions`
- `id` `UUID PRIMARY KEY`
- `repository_id` `UUID NOT NULL REFERENCES repositories(id) ON DELETE CASCADE`
- `commit_sha` `VARCHAR(40) NOT NULL`
- `index_status` `VARCHAR(32) NOT NULL CHECK (index_status IN ('PENDING', 'INDEXING', 'READY', 'PARTIAL', 'FAILED'))`
- `indexed_at` `TIMESTAMPTZ NULL`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:** `UNIQUE (repository_id, commit_sha)`, `UNIQUE (id, repository_id)`
- **Indexes:** `(repository_id, index_status, created_at DESC)`.

## 6. `repository_branches`
- `id` `UUID PRIMARY KEY`
- `repository_id` `UUID NOT NULL REFERENCES repositories(id) ON DELETE CASCADE`
- `branch_name` `VARCHAR(255) NOT NULL`
- `head_commit_sha` `VARCHAR(40) NOT NULL`
- `latest_version_id` `UUID NULL`
- `updated_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `UNIQUE (repository_id, branch_name)`
  - `FOREIGN KEY (latest_version_id, repository_id) REFERENCES repository_versions(id, repository_id) ON DELETE SET NULL (latest_version_id)`

## 7. `files`
- `id` `UUID PRIMARY KEY`
- `repository_version_id` `UUID NOT NULL REFERENCES repository_versions(id) ON DELETE CASCADE`
- `file_path` `TEXT NOT NULL`
- `previous_path` `TEXT NULL`
- `language` `VARCHAR(64) NOT NULL`
- `content_hash` `VARCHAR(64) NOT NULL`
- `line_count` `INTEGER NOT NULL CHECK (line_count >= 0)`
- `is_test` `BOOLEAN NOT NULL DEFAULT false`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:** `UNIQUE (repository_version_id, file_path)`, `UNIQUE (id, repository_version_id)`.
- **Indexes:** `content_hash`, `(repository_version_id, is_test)`.

## 8. `symbols`
- `id` `UUID PRIMARY KEY`
- `repository_version_id` `UUID NOT NULL REFERENCES repository_versions(id) ON DELETE CASCADE`
- `file_id` `UUID NOT NULL`
- `parent_symbol_id` `UUID NULL`
- `scip_symbol` `TEXT NULL`
- `qualified_name` `TEXT NOT NULL`
- `simple_name` `VARCHAR(255) NOT NULL`
- `kind` `VARCHAR(32) NOT NULL CHECK (kind IN ('MODULE', 'CLASS', 'INTERFACE', 'ENUM', 'RECORD', 'METHOD', 'CONSTRUCTOR', 'FIELD'))`
- `visibility` `VARCHAR(32) NULL`
- `signature` `TEXT NULL`
- `resolution_source` `VARCHAR(32) NOT NULL CHECK (resolution_source IN ('TREE_SITTER', 'SCIP', 'MERGED'))`
- `start_line` `INTEGER NOT NULL CHECK (start_line >= 1)`
- `end_line` `INTEGER NOT NULL CHECK (end_line >= start_line)`
- `is_test` `BOOLEAN NOT NULL DEFAULT false`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `UNIQUE (id, repository_version_id)`
  - `FOREIGN KEY (file_id, repository_version_id) REFERENCES files(id, repository_version_id) ON DELETE CASCADE`
  - `FOREIGN KEY (parent_symbol_id, repository_version_id) REFERENCES symbols(id, repository_version_id) ON DELETE SET NULL (parent_symbol_id)`
- **Indexes:** `(repository_version_id, scip_symbol)`, `(repository_version_id, qualified_name)`, `(repository_version_id, simple_name)`, `(file_id, start_line, end_line)`.

## 9. `dependency_edges`
- `id` `UUID PRIMARY KEY`
- `repository_version_id` `UUID NOT NULL REFERENCES repository_versions(id) ON DELETE CASCADE`
- `source_symbol_id` `UUID NOT NULL`
- `target_symbol_id` `UUID NOT NULL`
- `edge_type` `VARCHAR(32) NOT NULL CHECK (edge_type IN ('CALLS', 'EXTENDS', 'IMPLEMENTS', 'IMPORTS', 'TESTS', 'DEPENDS_ON'))`
- `provenance` `VARCHAR(32) NOT NULL CHECK (provenance IN ('SCIP', 'TREE_SITTER', 'DERIVED_CALL_GRAPH', 'HEURISTIC'))`
- `confidence` `REAL NOT NULL CHECK (confidence > 0.0 AND confidence <= 1.0)`
- `weight` `REAL NOT NULL DEFAULT 1.0 CHECK (weight > 0.0 AND weight <= 1.0)`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `CHECK (source_symbol_id <> target_symbol_id)`
  - `UNIQUE (repository_version_id, source_symbol_id, target_symbol_id, edge_type)`
  - `FOREIGN KEY (source_symbol_id, repository_version_id) REFERENCES symbols(id, repository_version_id) ON DELETE CASCADE`
  - `FOREIGN KEY (target_symbol_id, repository_version_id) REFERENCES symbols(id, repository_version_id) ON DELETE CASCADE`
- **Indexes:** `(repository_version_id, target_symbol_id, edge_type) INCLUDE (source_symbol_id, weight, confidence)`; `(repository_version_id, source_symbol_id, edge_type)`.

## 10. `code_chunks`
- `id` `UUID PRIMARY KEY`
- `repository_version_id` `UUID NOT NULL REFERENCES repository_versions(id) ON DELETE CASCADE`
- `file_id` `UUID NOT NULL`
- `symbol_id` `UUID NULL`
- `chunk_index` `INTEGER NOT NULL CHECK (chunk_index >= 0)`
- `content` `TEXT NOT NULL`
- `search_document` `TEXT NOT NULL`
- `search_vector` `TSVECTOR GENERATED ALWAYS AS (to_tsvector('simple', search_document)) STORED`
- `content_hash` `VARCHAR(64) NOT NULL`
- `token_count` `INTEGER NOT NULL CHECK (token_count >= 0)`
- `start_line` `INTEGER NOT NULL CHECK (start_line >= 1)`
- `end_line` `INTEGER NOT NULL CHECK (end_line >= start_line)`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `UNIQUE (file_id, chunk_index)`
  - `UNIQUE (id, repository_version_id)`
  - `FOREIGN KEY (file_id, repository_version_id) REFERENCES files(id, repository_version_id) ON DELETE CASCADE`
  - `FOREIGN KEY (symbol_id, repository_version_id) REFERENCES symbols(id, repository_version_id) ON DELETE SET NULL (symbol_id)`
- **Indexes:** GIN on `search_vector`; `content_hash`; `(repository_version_id, symbol_id)`.

## 11. `embedding_models`
- **Purpose:** Central registry for embedding models and atomic active-model cutover.
- `id` `UUID PRIMARY KEY`
- `provider` `VARCHAR(64) NOT NULL`
- `model_name` `VARCHAR(128) NOT NULL`
- `model_version` `VARCHAR(64) NOT NULL`
- `dimension` `INTEGER NOT NULL CHECK (dimension > 0)`
- `status` `VARCHAR(32) NOT NULL CHECK (status IN ('BUILDING', 'ACTIVE', 'RETIRED'))`
- `activated_at` `TIMESTAMPTZ NULL`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:** `UNIQUE (provider, model_name, model_version)`, `UNIQUE (id, dimension)`.
- **Indexes:** `CREATE UNIQUE INDEX uq_embedding_models_single_active ON embedding_models ((1)) WHERE status = 'ACTIVE'`.

## 12. `code_embeddings`
- `id` `UUID PRIMARY KEY`
- `repository_version_id` `UUID NOT NULL REFERENCES repository_versions(id) ON DELETE CASCADE`
- `chunk_id` `UUID NOT NULL`
- `embedding_model_id` `UUID NOT NULL`
- `embedding_dimension` `INTEGER NOT NULL CHECK (embedding_dimension > 0)`
- `status` `VARCHAR(32) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'INDEXED', 'FAILED'))`
- `retry_count` `INTEGER NOT NULL DEFAULT 0 CHECK (retry_count >= 0)`
- `error_message` `TEXT NULL`
- `embedding` `VECTOR NULL`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- `updated_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `UNIQUE (chunk_id, embedding_model_id)`
  - `CHECK (status <> 'INDEXED' OR embedding IS NOT NULL)`
  - `FOREIGN KEY (chunk_id, repository_version_id) REFERENCES code_chunks(id, repository_version_id) ON DELETE CASCADE`
  - `FOREIGN KEY (embedding_model_id, embedding_dimension) REFERENCES embedding_models(id, dimension) ON DELETE RESTRICT`
- **Indexes:**
  - Partial HNSW expression index per dimension: `CREATE INDEX ... USING hnsw ((embedding::vector(1536)) vector_cosine_ops) WHERE status = 'INDEXED' AND embedding_dimension = 1536`
  - `(repository_version_id, embedding_model_id, status)`.

## 13. `webhook_deliveries`
- `id` `UUID PRIMARY KEY`
- `github_delivery_id` `VARCHAR(128) NOT NULL UNIQUE`
- `installation_id` `UUID NULL REFERENCES github_installations(id) ON DELETE SET NULL`
- `repository_id` `UUID NULL REFERENCES repositories(id) ON DELETE SET NULL`
- `event_type` `VARCHAR(64) NOT NULL`
- `action` `VARCHAR(64) NULL`
- `payload_hash` `VARCHAR(64) NOT NULL`
- `event_metadata` `JSONB NOT NULL DEFAULT '{}'::jsonb`
- `status` `VARCHAR(32) NOT NULL CHECK (status IN ('RECEIVED', 'ENQUEUED', 'DUPLICATE', 'IGNORED', 'FAILED'))`
- `error_message` `TEXT NULL`
- `received_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- `processed_at` `TIMESTAMPTZ NULL`
- **Indexes:** `(status, received_at)`.

## 14. `pull_requests`
- `id` `UUID PRIMARY KEY`
- `repository_id` `UUID NOT NULL REFERENCES repositories(id) ON DELETE CASCADE`
- `github_pr_number` `INTEGER NOT NULL`
- `title` `TEXT NOT NULL`
- `author` `VARCHAR(255) NOT NULL`
- `base_branch` `VARCHAR(255) NOT NULL`
- `head_branch` `VARCHAR(255) NOT NULL`
- `latest_revision_id` `UUID NULL` *(FK added via `ALTER TABLE` after `pull_request_revisions`: `FOREIGN KEY (latest_revision_id, id) REFERENCES pull_request_revisions(id, pull_request_id) ON DELETE SET NULL (latest_revision_id) DEFERRABLE INITIALLY DEFERRED`)*
- `state` `VARCHAR(32) NOT NULL CHECK (state IN ('OPEN', 'CLOSED', 'MERGED'))`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- `updated_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:** `UNIQUE (repository_id, github_pr_number)`, `UNIQUE (id, repository_id)`.

## 15. `pull_request_revisions`
- `id` `UUID PRIMARY KEY`
- `pull_request_id` `UUID NOT NULL`
- `repository_id` `UUID NOT NULL`
- `revision_number` `INTEGER NOT NULL CHECK (revision_number >= 1)`
- `base_sha` `VARCHAR(40) NOT NULL`
- `head_sha` `VARCHAR(40) NOT NULL`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `UNIQUE (pull_request_id, base_sha, head_sha)`
  - `UNIQUE (pull_request_id, revision_number)`
  - `UNIQUE (id, pull_request_id)`
  - `UNIQUE (id, repository_id)`
  - `FOREIGN KEY (pull_request_id, repository_id) REFERENCES pull_requests(id, repository_id) ON DELETE CASCADE`

## 16. `pull_request_files`
- `id` `UUID PRIMARY KEY`
- `pull_request_revision_id` `UUID NOT NULL REFERENCES pull_request_revisions(id) ON DELETE CASCADE`
- `file_path` `TEXT NOT NULL`
- `previous_path` `TEXT NULL`
- `change_type` `VARCHAR(32) NOT NULL CHECK (change_type IN ('ADDED', 'MODIFIED', 'DELETED', 'RENAMED'))`
- `additions` `INTEGER NOT NULL DEFAULT 0`
- `deletions` `INTEGER NOT NULL DEFAULT 0`
- `patch` `TEXT NULL`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:** `UNIQUE (pull_request_revision_id, file_path)`.

## 17. `analysis_jobs`
- `id` `UUID PRIMARY KEY`
- `repository_id` `UUID NOT NULL REFERENCES repositories(id) ON DELETE CASCADE`
- `pull_request_revision_id` `UUID NULL`
- `repository_version_id` `UUID NULL`
- `webhook_delivery_id` `UUID NULL REFERENCES webhook_deliveries(id) ON DELETE SET NULL`
- `job_type` `VARCHAR(32) NOT NULL CHECK (job_type IN ('INDEX_REPOSITORY', 'ANALYZE_PR'))`
- `target_sha` `VARCHAR(40) NOT NULL`
- `idempotency_key` `VARCHAR(255) NOT NULL`
- `status` `VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED'))`
- `worker_id` `VARCHAR(128) NULL`
- `heartbeat_at` `TIMESTAMPTZ NULL`
- `lease_expires_at` `TIMESTAMPTZ NULL`
- `next_attempt_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- `attempt_count` `INTEGER NOT NULL DEFAULT 0`
- `max_attempts` `INTEGER NOT NULL DEFAULT 3`
- `error_message` `TEXT NULL`
- `enqueued_at` `TIMESTAMPTZ NULL`
- `started_at` `TIMESTAMPTZ NULL`
- `completed_at` `TIMESTAMPTZ NULL`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `UNIQUE (id, pull_request_revision_id)`
  - `FOREIGN KEY (pull_request_revision_id, repository_id) REFERENCES pull_request_revisions(id, repository_id) ON DELETE CASCADE`
  - `FOREIGN KEY (repository_version_id, repository_id) REFERENCES repository_versions(id, repository_id) ON DELETE SET NULL (repository_version_id)`
  - `CHECK (job_type <> 'ANALYZE_PR' OR pull_request_revision_id IS NOT NULL)`
- **Indexes:**
  - Partial unique index: `idempotency_key WHERE status IN ('PENDING', 'RUNNING')`
  - Claim index: `(status, next_attempt_at)` WHERE `status = 'PENDING'`
  - Lease expiry index: `(status, lease_expires_at)` WHERE `status = 'RUNNING'`
  - Unenqueued sweeper index: `(created_at)` WHERE `status = 'PENDING' AND enqueued_at IS NULL`.

## 18. `review_findings`
- `id` `UUID PRIMARY KEY`
- `repository_id` `UUID NOT NULL`
- `pull_request_revision_id` `UUID NOT NULL`
- `analysis_job_id` `UUID NOT NULL`
- `analyzed_repository_version_id` `UUID NOT NULL`
- `symbol_id` `UUID NULL`
- `source` `VARCHAR(32) NOT NULL CHECK (source IN ('DETERMINISTIC', 'AI_REASONING'))`
- `severity` `VARCHAR(32) NOT NULL CHECK (severity IN ('CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO'))`
- `category` `VARCHAR(64) NOT NULL`
- `file_path` `TEXT NOT NULL`
- `start_line` `INTEGER NOT NULL CHECK (start_line >= 1)`
- `end_line` `INTEGER NOT NULL CHECK (end_line >= start_line)`
- `confidence` `REAL NOT NULL CHECK (confidence >= 0.0 AND confidence <= 1.0)`
- `title` `TEXT NOT NULL`
- `body` `TEXT NOT NULL`
- `suggested_fix` `TEXT NULL`
- `published_to_github` `BOOLEAN NOT NULL DEFAULT false`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `UNIQUE (id, repository_id)`
  - `FOREIGN KEY (pull_request_revision_id, repository_id) REFERENCES pull_request_revisions(id, repository_id) ON DELETE CASCADE`
  - `FOREIGN KEY (analysis_job_id, pull_request_revision_id) REFERENCES analysis_jobs(id, pull_request_revision_id) ON DELETE CASCADE`
  - `FOREIGN KEY (analyzed_repository_version_id, repository_id) REFERENCES repository_versions(id, repository_id) ON DELETE RESTRICT`
  - `FOREIGN KEY (symbol_id, analyzed_repository_version_id) REFERENCES symbols(id, repository_version_id) ON DELETE SET NULL (symbol_id)`
- **Indexes:** `(pull_request_revision_id, severity)`, `analysis_job_id`.

## 19. `finding_evidence`
- `id` `UUID PRIMARY KEY`
- `repository_id` `UUID NOT NULL`
- `finding_id` `UUID NOT NULL`
- `evidence_repository_version_id` `UUID NOT NULL`
- `symbol_id` `UUID NULL`
- `file_path` `TEXT NOT NULL`
- `start_line` `INTEGER NOT NULL CHECK (start_line >= 1)`
- `end_line` `INTEGER NOT NULL CHECK (end_line >= start_line)`
- `excerpt` `TEXT NOT NULL`
- `evidence_type` `VARCHAR(32) NOT NULL CHECK (evidence_type IN ('DIFF_HUNK', 'CALLER', 'CALLEE', 'CONTRACT', 'TEST_GAP'))`
- `created_at` `TIMESTAMPTZ NOT NULL DEFAULT now()`
- **Constraints:**
  - `FOREIGN KEY (finding_id, repository_id) REFERENCES review_findings(id, repository_id) ON DELETE CASCADE`
  - `FOREIGN KEY (evidence_repository_version_id, repository_id) REFERENCES repository_versions(id, repository_id) ON DELETE RESTRICT`
  - `FOREIGN KEY (symbol_id, evidence_repository_version_id) REFERENCES symbols(id, repository_version_id) ON DELETE SET NULL (symbol_id)`
- **Indexes:** `finding_id`.
