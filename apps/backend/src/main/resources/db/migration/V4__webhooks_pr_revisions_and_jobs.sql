-- ==============================================================================
-- V4: Webhook Deliveries, Pull Requests, PR Revisions, PR Files, and Analysis Jobs
-- ==============================================================================

CREATE TABLE webhook_deliveries (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    github_delivery_id  VARCHAR(128) NOT NULL UNIQUE,
    installation_id     UUID NULL REFERENCES github_installations (id) ON DELETE SET NULL,
    repository_id       UUID NULL REFERENCES repositories (id) ON DELETE SET NULL,
    event_type          VARCHAR(64) NOT NULL,
    action              VARCHAR(64) NULL,
    payload_hash        VARCHAR(64) NOT NULL,
    event_metadata      JSONB NOT NULL DEFAULT '{}'::jsonb,
    status              VARCHAR(32) NOT NULL CHECK (status IN ('RECEIVED', 'ENQUEUED', 'DUPLICATE', 'IGNORED', 'FAILED')),
    error_message       TEXT NULL,
    received_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at        TIMESTAMPTZ NULL
);

CREATE INDEX idx_webhook_deliveries_status_received ON webhook_deliveries (status, received_at);

CREATE TABLE pull_requests (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id       UUID NOT NULL REFERENCES repositories (id) ON DELETE CASCADE,
    github_pr_number    INTEGER NOT NULL,
    title               TEXT NOT NULL,
    author              VARCHAR(255) NOT NULL,
    base_branch         VARCHAR(255) NOT NULL,
    head_branch         VARCHAR(255) NOT NULL,
    latest_revision_id  UUID NULL,
    state               VARCHAR(32) NOT NULL CHECK (state IN ('OPEN', 'CLOSED', 'MERGED')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_pull_requests_repo_number UNIQUE (repository_id, github_pr_number),
    CONSTRAINT uq_pull_requests_id_repo UNIQUE (id, repository_id)
);

CREATE TABLE pull_request_revisions (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    pull_request_id UUID NOT NULL,
    repository_id   UUID NOT NULL,
    revision_number INTEGER NOT NULL CHECK (revision_number >= 1),
    base_sha        VARCHAR(40) NOT NULL,
    head_sha        VARCHAR(40) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_pr_revisions_pr_shas UNIQUE (pull_request_id, base_sha, head_sha),
    CONSTRAINT uq_pr_revisions_pr_number UNIQUE (pull_request_id, revision_number),
    CONSTRAINT uq_pr_revisions_id_pr UNIQUE (id, pull_request_id),
    CONSTRAINT uq_pr_revisions_id_repo UNIQUE (id, repository_id),
    CONSTRAINT fk_pr_revisions_pr_repo
        FOREIGN KEY (pull_request_id, repository_id)
        REFERENCES pull_requests (id, repository_id)
        ON DELETE CASCADE
);

ALTER TABLE pull_requests
    ADD CONSTRAINT fk_pull_requests_latest_revision
    FOREIGN KEY (latest_revision_id, id)
    REFERENCES pull_request_revisions (id, pull_request_id)
    ON DELETE SET NULL (latest_revision_id)
    DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE pull_request_files (
    id                          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    pull_request_revision_id    UUID NOT NULL REFERENCES pull_request_revisions (id) ON DELETE CASCADE,
    file_path                   TEXT NOT NULL,
    previous_path               TEXT NULL,
    change_type                 VARCHAR(32) NOT NULL CHECK (change_type IN ('ADDED', 'MODIFIED', 'DELETED', 'RENAMED')),
    additions                   INTEGER NOT NULL DEFAULT 0,
    deletions                   INTEGER NOT NULL DEFAULT 0,
    patch                       TEXT NULL,
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_pr_files_revision_path UNIQUE (pull_request_revision_id, file_path)
);

CREATE TABLE analysis_jobs (
    id                          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id               UUID NOT NULL REFERENCES repositories (id) ON DELETE CASCADE,
    pull_request_revision_id    UUID NULL,
    repository_version_id       UUID NULL,
    webhook_delivery_id         UUID NULL REFERENCES webhook_deliveries (id) ON DELETE SET NULL,
    job_type                    VARCHAR(32) NOT NULL CHECK (job_type IN ('INDEX_REPOSITORY', 'ANALYZE_PR')),
    target_sha                  VARCHAR(40) NOT NULL,
    idempotency_key             VARCHAR(255) NOT NULL,
    status                      VARCHAR(32) NOT NULL CHECK (
                                    status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')
                                ),
    worker_id                   VARCHAR(128) NULL,
    heartbeat_at                TIMESTAMPTZ NULL,
    lease_expires_at            TIMESTAMPTZ NULL,
    next_attempt_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    attempt_count               INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    max_attempts                INTEGER NOT NULL DEFAULT 3 CHECK (max_attempts >= 1),
    error_message               TEXT NULL,
    enqueued_at                 TIMESTAMPTZ NULL,
    started_at                  TIMESTAMPTZ NULL,
    completed_at                TIMESTAMPTZ NULL,
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_analysis_jobs_id_pr_revision UNIQUE (id, pull_request_revision_id),
    CONSTRAINT chk_analysis_jobs_pr_revision_required
        CHECK (job_type <> 'ANALYZE_PR' OR pull_request_revision_id IS NOT NULL),
    CONSTRAINT fk_analysis_jobs_pr_revision_repo
        FOREIGN KEY (pull_request_revision_id, repository_id)
        REFERENCES pull_request_revisions (id, repository_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_analysis_jobs_repo_version
        FOREIGN KEY (repository_version_id, repository_id)
        REFERENCES repository_versions (id, repository_id)
        ON DELETE SET NULL (repository_version_id)
);

CREATE UNIQUE INDEX uq_analysis_jobs_active_idempotency
    ON analysis_jobs (idempotency_key)
    WHERE status IN ('PENDING', 'RUNNING');

CREATE INDEX idx_analysis_jobs_claim_pending
    ON analysis_jobs (status, next_attempt_at, created_at)
    WHERE status = 'PENDING';

CREATE INDEX idx_analysis_jobs_expired_leases
    ON analysis_jobs (status, lease_expires_at)
    WHERE status = 'RUNNING';

CREATE INDEX idx_analysis_jobs_unenqueued_sweeper
    ON analysis_jobs (created_at)
    WHERE status = 'PENDING' AND enqueued_at IS NULL;
