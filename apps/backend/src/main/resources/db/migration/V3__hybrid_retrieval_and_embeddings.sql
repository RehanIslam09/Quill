-- ==============================================================================
-- V3: Hybrid Retrieval (Code Chunks, Embedding Models, and Code Embeddings)
-- ==============================================================================

CREATE TABLE code_chunks (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_version_id   UUID NOT NULL REFERENCES repository_versions (id) ON DELETE CASCADE,
    file_id                 UUID NOT NULL,
    symbol_id               UUID NULL,
    chunk_index             INTEGER NOT NULL CHECK (chunk_index >= 0),
    content                 TEXT NOT NULL,
    search_document         TEXT NOT NULL,
    search_vector           TSVECTOR GENERATED ALWAYS AS (to_tsvector('simple', search_document)) STORED,
    content_hash            VARCHAR(64) NOT NULL,
    token_count             INTEGER NOT NULL CHECK (token_count >= 0),
    start_line              INTEGER NOT NULL CHECK (start_line >= 1),
    end_line                INTEGER NOT NULL CHECK (end_line >= start_line),
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_code_chunks_file_index UNIQUE (file_id, chunk_index),
    CONSTRAINT uq_code_chunks_id_version UNIQUE (id, repository_version_id),
    CONSTRAINT fk_code_chunks_file_version
        FOREIGN KEY (file_id, repository_version_id)
        REFERENCES files (id, repository_version_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_code_chunks_symbol_version
        FOREIGN KEY (symbol_id, repository_version_id)
        REFERENCES symbols (id, repository_version_id)
        ON DELETE SET NULL (symbol_id)
);

CREATE INDEX idx_code_chunks_search_vector ON code_chunks USING GIN (search_vector);
CREATE INDEX idx_code_chunks_content_hash ON code_chunks (content_hash);
CREATE INDEX idx_code_chunks_version_symbol ON code_chunks (repository_version_id, symbol_id);

CREATE TABLE embedding_models (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    provider        VARCHAR(64) NOT NULL,
    model_name      VARCHAR(128) NOT NULL,
    model_version   VARCHAR(64) NOT NULL,
    dimension       INTEGER NOT NULL CHECK (dimension > 0),
    status          VARCHAR(32) NOT NULL CHECK (status IN ('BUILDING', 'ACTIVE', 'RETIRED')),
    activated_at    TIMESTAMPTZ NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_embedding_models_identity UNIQUE (provider, model_name, model_version),
    CONSTRAINT uq_embedding_models_id_dimension UNIQUE (id, dimension)
);

CREATE UNIQUE INDEX uq_embedding_models_single_active ON embedding_models ((1))
    WHERE status = 'ACTIVE';

CREATE TABLE code_embeddings (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_version_id   UUID NOT NULL REFERENCES repository_versions (id) ON DELETE CASCADE,
    chunk_id                UUID NOT NULL,
    embedding_model_id      UUID NOT NULL,
    embedding_dimension     INTEGER NOT NULL CHECK (embedding_dimension > 0),
    status                  VARCHAR(32) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'INDEXED', 'FAILED')),
    retry_count             INTEGER NOT NULL DEFAULT 0 CHECK (retry_count >= 0),
    error_message           TEXT NULL,
    embedding               VECTOR NULL,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_code_embeddings_chunk_model UNIQUE (chunk_id, embedding_model_id),
    CONSTRAINT chk_code_embeddings_vector_when_indexed CHECK (status <> 'INDEXED' OR embedding IS NOT NULL),
    CONSTRAINT fk_code_embeddings_chunk_version
        FOREIGN KEY (chunk_id, repository_version_id)
        REFERENCES code_chunks (id, repository_version_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_code_embeddings_model_dimension
        FOREIGN KEY (embedding_model_id, embedding_dimension)
        REFERENCES embedding_models (id, dimension)
        ON DELETE RESTRICT
);

CREATE INDEX idx_code_embeddings_version_model_status
    ON code_embeddings (repository_version_id, embedding_model_id, status);

CREATE INDEX idx_code_embeddings_hnsw_1536
    ON code_embeddings USING hnsw ((embedding::vector(1536)) vector_cosine_ops)
    WHERE status = 'INDEXED' AND embedding_dimension = 1536;
