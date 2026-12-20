-- ==============================================================================
-- V2: Repository Snapshots, Branches, Files, Symbols, and Dependency Edges
-- ==============================================================================

CREATE TABLE repository_versions (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id   UUID NOT NULL REFERENCES repositories (id) ON DELETE CASCADE,
    commit_sha      VARCHAR(40) NOT NULL,
    index_status    VARCHAR(32) NOT NULL CHECK (index_status IN ('PENDING', 'INDEXING', 'READY', 'PARTIAL', 'FAILED')),
    indexed_at      TIMESTAMPTZ NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_repository_versions_repo_commit UNIQUE (repository_id, commit_sha),
    CONSTRAINT uq_repository_versions_id_repo UNIQUE (id, repository_id)
);

CREATE INDEX idx_repository_versions_repo_status ON repository_versions (repository_id, index_status, created_at DESC);

CREATE TABLE repository_branches (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id       UUID NOT NULL REFERENCES repositories (id) ON DELETE CASCADE,
    branch_name         VARCHAR(255) NOT NULL,
    head_commit_sha     VARCHAR(40) NOT NULL,
    latest_version_id   UUID NULL,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_repository_branches_repo_name UNIQUE (repository_id, branch_name),
    CONSTRAINT fk_repository_branches_latest_version
        FOREIGN KEY (latest_version_id, repository_id)
        REFERENCES repository_versions (id, repository_id)
        ON DELETE SET NULL (latest_version_id)
);

CREATE INDEX idx_repository_branches_latest_version ON repository_branches (repository_id, latest_version_id);

CREATE TABLE files (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_version_id   UUID NOT NULL REFERENCES repository_versions (id) ON DELETE CASCADE,
    file_path               TEXT NOT NULL,
    previous_path           TEXT NULL,
    language                VARCHAR(64) NOT NULL,
    content_hash            VARCHAR(64) NOT NULL,
    line_count              INTEGER NOT NULL CHECK (line_count >= 0),
    is_test                 BOOLEAN NOT NULL DEFAULT false,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_files_version_path UNIQUE (repository_version_id, file_path),
    CONSTRAINT uq_files_id_version UNIQUE (id, repository_version_id)
);

CREATE INDEX idx_files_content_hash ON files (content_hash);
CREATE INDEX idx_files_version_is_test ON files (repository_version_id, is_test);

CREATE TABLE symbols (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_version_id   UUID NOT NULL REFERENCES repository_versions (id) ON DELETE CASCADE,
    file_id                 UUID NOT NULL,
    parent_symbol_id        UUID NULL,
    scip_symbol             TEXT NULL,
    qualified_name          TEXT NOT NULL,
    simple_name             VARCHAR(255) NOT NULL,
    kind                    VARCHAR(32) NOT NULL CHECK (
                                kind IN ('MODULE', 'CLASS', 'INTERFACE', 'ENUM', 'RECORD', 'METHOD', 'CONSTRUCTOR', 'FIELD')
                            ),
    visibility              VARCHAR(32) NULL,
    signature               TEXT NULL,
    resolution_source       VARCHAR(32) NOT NULL CHECK (resolution_source IN ('TREE_SITTER', 'SCIP', 'MERGED')),
    start_line              INTEGER NOT NULL CHECK (start_line >= 1),
    end_line                INTEGER NOT NULL CHECK (end_line >= start_line),
    is_test                 BOOLEAN NOT NULL DEFAULT false,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_symbols_id_version UNIQUE (id, repository_version_id),
    CONSTRAINT fk_symbols_file_version
        FOREIGN KEY (file_id, repository_version_id)
        REFERENCES files (id, repository_version_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_symbols_parent_version
        FOREIGN KEY (parent_symbol_id, repository_version_id)
        REFERENCES symbols (id, repository_version_id)
        ON DELETE SET NULL (parent_symbol_id)
);

CREATE INDEX idx_symbols_version_scip ON symbols (repository_version_id, scip_symbol);
CREATE INDEX idx_symbols_version_qualified ON symbols (repository_version_id, qualified_name);
CREATE INDEX idx_symbols_version_simple ON symbols (repository_version_id, simple_name);
CREATE INDEX idx_symbols_file_span ON symbols (file_id, start_line, end_line);

CREATE TABLE dependency_edges (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_version_id   UUID NOT NULL REFERENCES repository_versions (id) ON DELETE CASCADE,
    source_symbol_id        UUID NOT NULL,
    target_symbol_id        UUID NOT NULL,
    edge_type               VARCHAR(32) NOT NULL CHECK (
                                edge_type IN ('CALLS', 'EXTENDS', 'IMPLEMENTS', 'IMPORTS', 'TESTS', 'DEPENDS_ON')
                            ),
    provenance              VARCHAR(32) NOT NULL CHECK (
                                provenance IN ('SCIP', 'TREE_SITTER', 'DERIVED_CALL_GRAPH', 'HEURISTIC')
                            ),
    confidence              REAL NOT NULL CHECK (confidence > 0.0 AND confidence <= 1.0),
    weight                  REAL NOT NULL DEFAULT 1.0 CHECK (weight > 0.0 AND weight <= 1.0),
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_dependency_edges_no_self_loop CHECK (source_symbol_id <> target_symbol_id),
    CONSTRAINT uq_dependency_edges_unique UNIQUE (repository_version_id, source_symbol_id, target_symbol_id, edge_type),
    CONSTRAINT fk_dependency_edges_source_version
        FOREIGN KEY (source_symbol_id, repository_version_id)
        REFERENCES symbols (id, repository_version_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_dependency_edges_target_version
        FOREIGN KEY (target_symbol_id, repository_version_id)
        REFERENCES symbols (id, repository_version_id)
        ON DELETE CASCADE
);

CREATE INDEX idx_dependency_edges_reverse ON dependency_edges (repository_version_id, target_symbol_id, edge_type)
    INCLUDE (source_symbol_id, weight, confidence);
CREATE INDEX idx_dependency_edges_forward ON dependency_edges (repository_version_id, source_symbol_id, edge_type);
