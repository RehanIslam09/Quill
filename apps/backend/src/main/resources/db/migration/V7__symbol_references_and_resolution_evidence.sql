-- ==============================================================================
-- V7: Version-Scoped Symbol References and Resolution Evidence Ledger
-- ==============================================================================

CREATE TABLE symbol_references (
    id                           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_version_id        UUID NOT NULL REFERENCES repository_versions (id) ON DELETE CASCADE,
    source_file_id               UUID NOT NULL,
    source_symbol_id             UUID NULL,
    target_symbol_id             UUID NULL,
    reference_key                VARCHAR(64) NOT NULL,
    reference_kind               VARCHAR(32) NOT NULL CHECK (
                                     reference_kind IN (
                                         'IMPORT', 'EXTENDS', 'IMPLEMENTS', 'TYPE_REF', 'ANNOTATION',
                                         'THROWS', 'CALL', 'CONSTRUCTOR_CALL', 'FIELD_ACCESS', 'METHOD_REF'
                                     )
                                 ),
    candidate_target_name        TEXT NOT NULL,
    qualifier                    TEXT NULL,
    arity                        INTEGER NULL CHECK (arity IS NULL OR arity >= 0),
    resolution_status            VARCHAR(24) NOT NULL CHECK (
                                     resolution_status IN (
                                         'RESOLVED', 'UNRESOLVED', 'AMBIGUOUS', 'EXTERNAL', 'UNSUPPORTED'
                                     )
                                 ),
    resolution_method            VARCHAR(48) NOT NULL CHECK (
                                     resolution_method IN (
                                         'FULLY_QUALIFIED_NAME', 'ENCLOSING_TYPE', 'EXPLICIT_IMPORT',
                                         'SAME_PACKAGE', 'WILDCARD_IMPORT', 'JAVA_LANG', 'STATIC_IMPORT',
                                         'MEMBER_LOOKUP', 'INHERITANCE_LOOKUP', 'CONSTRUCTOR_LOOKUP',
                                         'RECEIVER_FIELD_TYPE_LOOKUP', 'EXTERNAL_NAMESPACE',
                                         'EXTERNAL_IMPORT', 'NONE'
                                     )
                                 ),
    candidate_target_symbol_keys TEXT[] NOT NULL DEFAULT '{}',
    external_fqn                 TEXT NULL,
    diagnostic_code              VARCHAR(64) NULL,
    start_byte                   INTEGER NOT NULL CHECK (start_byte >= 0),
    end_byte                     INTEGER NOT NULL CHECK (end_byte >= start_byte),
    start_line                   INTEGER NOT NULL CHECK (start_line >= 1),
    end_line                     INTEGER NOT NULL CHECK (end_line >= start_line),
    start_column                 INTEGER NOT NULL CHECK (start_column >= 0),
    end_column                   INTEGER NOT NULL CHECK (end_column >= 0),
    attribution_status           VARCHAR(32) NOT NULL CHECK (
                                     attribution_status IN (
                                         'ATTRIBUTED', 'FILE_LEVEL', 'UNATTRIBUTED_INITIALIZER',
                                         'UNATTRIBUTED_SYNTAX_ERROR', 'UNATTRIBUTED_OTHER'
                                     )
                                 ),
    provenance                   VARCHAR(32) NOT NULL CHECK (
                                     provenance IN ('SCIP', 'TREE_SITTER', 'DERIVED_CALL_GRAPH', 'HEURISTIC')
                                 ),
    created_at                   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_symbol_references_version_key UNIQUE (repository_version_id, reference_key),
    CONSTRAINT fk_symbol_references_source_file_version
        FOREIGN KEY (source_file_id, repository_version_id)
        REFERENCES files (id, repository_version_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_symbol_references_source_symbol_version
        FOREIGN KEY (source_symbol_id, repository_version_id)
        REFERENCES symbols (id, repository_version_id)
        ON DELETE SET NULL (source_symbol_id),
    CONSTRAINT fk_symbol_references_target_symbol_version
        FOREIGN KEY (target_symbol_id, repository_version_id)
        REFERENCES symbols (id, repository_version_id)
        ON DELETE SET NULL (target_symbol_id)
);

CREATE INDEX idx_symbol_references_version_source_file
    ON symbol_references (repository_version_id, source_file_id);

CREATE INDEX idx_symbol_references_version_source_symbol
    ON symbol_references (repository_version_id, source_symbol_id);

CREATE INDEX idx_symbol_references_version_target_symbol
    ON symbol_references (repository_version_id, target_symbol_id);

CREATE INDEX idx_symbol_references_version_status
    ON symbol_references (repository_version_id, resolution_status);

CREATE INDEX idx_symbol_references_version_kind
    ON symbol_references (repository_version_id, reference_kind);
