-- ==============================================================================
-- V6: Semantic Symbol Identity, Metadata, Byte Spans, and ANNOTATION Kind
-- ==============================================================================

ALTER TABLE symbols
    DROP CONSTRAINT symbols_kind_check,
    ADD CONSTRAINT symbols_kind_check CHECK (
        kind IN ('MODULE', 'CLASS', 'INTERFACE', 'ENUM', 'RECORD', 'ANNOTATION', 'METHOD', 'CONSTRUCTOR', 'FIELD')
    );

ALTER TABLE symbols
    ADD COLUMN symbol_key          TEXT NOT NULL DEFAULT ('legacy:' || gen_random_uuid()::text),
    ADD COLUMN identity_version    VARCHAR(32) NOT NULL DEFAULT 'quill-java-sym-v1',
    ADD COLUMN canonical_signature TEXT NULL,
    ADD COLUMN modifiers           TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN annotations         TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN type_parameters     TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN return_type         TEXT NULL,
    ADD COLUMN extends_types       TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN implements_types    TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN throws_types        TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN start_byte          INTEGER NULL CHECK (start_byte IS NULL OR start_byte >= 0),
    ADD COLUMN end_byte            INTEGER NULL CHECK (
                                       end_byte IS NULL OR (start_byte IS NOT NULL AND end_byte >= start_byte)
                                   ),
    ADD COLUMN extraction_status   VARCHAR(32) NOT NULL DEFAULT 'PARSED'
                                       CHECK (extraction_status IN ('PARSED', 'PARSED_WITH_ERRORS'));

ALTER TABLE symbols
    ADD CONSTRAINT uq_symbols_version_key UNIQUE (repository_version_id, symbol_key);

CREATE INDEX idx_symbols_file_id ON symbols (file_id);
