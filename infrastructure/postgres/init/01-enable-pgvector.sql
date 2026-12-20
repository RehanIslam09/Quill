-- ==============================================================================
-- Quill PostgreSQL Initialization Script
-- Runs automatically on first container startup when the data volume is empty.
-- Enables pgvector only; application schema migrations are deferred to Phase 1B+.
-- ==============================================================================

CREATE EXTENSION IF NOT EXISTS vector;
