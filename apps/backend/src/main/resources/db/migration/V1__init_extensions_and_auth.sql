-- ==============================================================================
-- V1: Extensions, Users, GitHub Installations, Repositories, and Connections
-- ==============================================================================

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE users (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    github_user_id  BIGINT NOT NULL UNIQUE,
    github_login    VARCHAR(255) NOT NULL,
    email           VARCHAR(320) NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_users_github_login ON users (github_login);

CREATE TABLE github_installations (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    github_installation_id  BIGINT NOT NULL UNIQUE,
    installed_by_user_id    UUID NULL REFERENCES users (id) ON DELETE SET NULL,
    account_login           VARCHAR(255) NOT NULL,
    account_type            VARCHAR(32) NOT NULL CHECK (account_type IN ('USER', 'ORGANIZATION')),
    status                  VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DELETED')),
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_github_installations_installed_by ON github_installations (installed_by_user_id);

CREATE TABLE repositories (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    installation_id         UUID NOT NULL REFERENCES github_installations (id) ON DELETE RESTRICT,
    github_repo_id          BIGINT NOT NULL UNIQUE,
    owner                   VARCHAR(255) NOT NULL,
    name                    VARCHAR(255) NOT NULL,
    full_name               VARCHAR(512) NOT NULL UNIQUE,
    default_branch          VARCHAR(255) NOT NULL DEFAULT 'main',
    primary_language        VARCHAR(64) NULL,
    is_private              BOOLEAN NOT NULL DEFAULT true,
    status                  VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'ERROR', 'ARCHIVED', 'PENDING_DELETE')),
    marked_for_deletion_at  TIMESTAMPTZ NULL,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_repositories_installation_id ON repositories (installation_id);
CREATE INDEX idx_repositories_pending_delete ON repositories (status, marked_for_deletion_at)
    WHERE marked_for_deletion_at IS NOT NULL;

CREATE TABLE repository_connections (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    repository_id   UUID NOT NULL REFERENCES repositories (id) ON DELETE CASCADE,
    role            VARCHAR(32) NOT NULL CHECK (role IN ('OWNER', 'MAINTAINER', 'VIEWER')),
    verified_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_repository_connections_user_repo UNIQUE (user_id, repository_id)
);

CREATE INDEX idx_repository_connections_repo_id ON repository_connections (repository_id);
