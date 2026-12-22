-- ==============================================================================
-- V8: Immutable PR Change Sets, Extended PR Changed Files, and Normalized Hunks
-- ==============================================================================

CREATE TABLE pull_request_change_sets (
    id                          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id               UUID NOT NULL REFERENCES repositories (id) ON DELETE CASCADE,
    pull_request_id             UUID NOT NULL,
    pull_request_revision_id    UUID NOT NULL,
    analysis_job_id             UUID NULL,
    change_set_key              VARCHAR(128) NOT NULL,
    base_sha                    VARCHAR(40) NOT NULL,
    head_sha                    VARCHAR(40) NOT NULL,
    merge_base_sha              VARCHAR(40) NOT NULL,
    merge_base_count            INTEGER NOT NULL CHECK (merge_base_count >= 1),
    diff_strategy               VARCHAR(32) NOT NULL DEFAULT 'THREE_DOT_MERGE_BASE'
                                    CHECK (diff_strategy IN ('THREE_DOT_MERGE_BASE')),
    algorithm_version           VARCHAR(64) NOT NULL,
    base_repository_version_id  UUID NULL,
    head_repository_version_id  UUID NULL,
    status                      VARCHAR(32) NOT NULL
                                    CHECK (status IN ('PENDING', 'COMPLETED', 'PARTIAL', 'FAILED')),
    total_files_discovered      INTEGER NOT NULL DEFAULT 0 CHECK (total_files_discovered >= 0),
    total_files_changed         INTEGER NOT NULL DEFAULT 0 CHECK (total_files_changed >= 0),
    total_additions             INTEGER NOT NULL DEFAULT 0 CHECK (total_additions >= 0),
    total_deletions             INTEGER NOT NULL DEFAULT 0 CHECK (total_deletions >= 0),
    total_hunks                 INTEGER NOT NULL DEFAULT 0 CHECK (total_hunks >= 0),
    total_patch_bytes           BIGINT NOT NULL DEFAULT 0 CHECK (total_patch_bytes >= 0),
    binary_file_count           INTEGER NOT NULL DEFAULT 0 CHECK (binary_file_count >= 0),
    unsupported_file_count      INTEGER NOT NULL DEFAULT 0 CHECK (unsupported_file_count >= 0),
    truncated                   BOOLEAN NOT NULL DEFAULT false,
    truncation_reason           VARCHAR(128) NULL,
    error_message               TEXT NULL,
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at                TIMESTAMPTZ NULL,
    CONSTRAINT uq_pr_change_sets_key UNIQUE (change_set_key),
    CONSTRAINT uq_pr_change_sets_id_repo UNIQUE (id, repository_id),
    CONSTRAINT uq_pr_change_sets_id_rev UNIQUE (id, pull_request_revision_id),
    CONSTRAINT uq_pr_change_sets_rev_merge_algo
        UNIQUE (pull_request_revision_id, merge_base_sha, algorithm_version),
    CONSTRAINT fk_pr_change_sets_pr_repo
        FOREIGN KEY (pull_request_id, repository_id)
        REFERENCES pull_requests (id, repository_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_pr_change_sets_revision_pr
        FOREIGN KEY (pull_request_revision_id, pull_request_id)
        REFERENCES pull_request_revisions (id, pull_request_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_pr_change_sets_revision_repo
        FOREIGN KEY (pull_request_revision_id, repository_id)
        REFERENCES pull_request_revisions (id, repository_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_pr_change_sets_job_rev
        FOREIGN KEY (analysis_job_id, pull_request_revision_id)
        REFERENCES analysis_jobs (id, pull_request_revision_id)
        ON DELETE SET NULL (analysis_job_id),
    CONSTRAINT fk_pr_change_sets_base_version
        FOREIGN KEY (base_repository_version_id, repository_id)
        REFERENCES repository_versions (id, repository_id)
        ON DELETE SET NULL (base_repository_version_id),
    CONSTRAINT fk_pr_change_sets_head_version
        FOREIGN KEY (head_repository_version_id, repository_id)
        REFERENCES repository_versions (id, repository_id)
        ON DELETE SET NULL (head_repository_version_id)
);

CREATE INDEX idx_pr_change_sets_repo_rev_status
    ON pull_request_change_sets (repository_id, pull_request_revision_id, status, created_at DESC);

CREATE INDEX idx_pr_change_sets_head_version
    ON pull_request_change_sets (head_repository_version_id)
    WHERE head_repository_version_id IS NOT NULL;

CREATE INDEX idx_pr_change_sets_base_version
    ON pull_request_change_sets (base_repository_version_id)
    WHERE base_repository_version_id IS NOT NULL;

-- Extend pull_request_files (introduced in V4 with zero prior writers) to belong to an immutable change set.
ALTER TABLE pull_request_files
    DROP CONSTRAINT uq_pr_files_revision_path;

DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    SELECT conname
    INTO constraint_name
    FROM pg_constraint
    WHERE conrelid = 'pull_request_files'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE '%change_type%';
    IF constraint_name IS NOT NULL THEN
        EXECUTE format('ALTER TABLE pull_request_files DROP CONSTRAINT %I', constraint_name);
    END IF;
END $$;

ALTER TABLE pull_request_files
    ADD COLUMN repository_id        UUID NOT NULL,
    ADD COLUMN change_set_id        UUID NOT NULL,
    ADD COLUMN file_index           INTEGER NOT NULL DEFAULT 0 CHECK (file_index >= 0),
    ADD COLUMN language             VARCHAR(64) NULL,
    ADD COLUMN old_file_mode        VARCHAR(16) NULL,
    ADD COLUMN new_file_mode        VARCHAR(16) NULL,
    ADD COLUMN old_blob_sha         VARCHAR(40) NULL,
    ADD COLUMN new_blob_sha         VARCHAR(40) NULL,
    ADD COLUMN rename_score         INTEGER NULL
        CHECK (rename_score IS NULL OR (rename_score >= 0 AND rename_score <= 100)),
    ADD COLUMN is_binary            BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN is_unsupported       BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN unsupported_reason   VARCHAR(64) NULL,
    ADD COLUMN hunks_truncated      BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN patch_bytes          INTEGER NOT NULL DEFAULT 0 CHECK (patch_bytes >= 0),
    ADD CONSTRAINT chk_pr_files_change_type CHECK (
        change_type IN (
            'ADDED', 'MODIFIED', 'DELETED', 'RENAMED', 'COPIED',
            'TYPE_CHANGED', 'BINARY', 'MODE_CHANGED', 'UNSUPPORTED'
        )
    ),
    ADD CONSTRAINT uq_pr_files_id_repo UNIQUE (id, repository_id),
    ADD CONSTRAINT uq_pr_files_id_change_set UNIQUE (id, change_set_id),
    ADD CONSTRAINT uq_pr_files_change_set_path UNIQUE (change_set_id, file_path),
    ADD CONSTRAINT uq_pr_files_change_set_order UNIQUE (change_set_id, file_index),
    ADD CONSTRAINT fk_pr_files_change_set_repo
        FOREIGN KEY (change_set_id, repository_id)
        REFERENCES pull_request_change_sets (id, repository_id)
        ON DELETE CASCADE,
    ADD CONSTRAINT fk_pr_files_change_set_rev
        FOREIGN KEY (change_set_id, pull_request_revision_id)
        REFERENCES pull_request_change_sets (id, pull_request_revision_id)
        ON DELETE CASCADE,
    ADD CONSTRAINT fk_pr_files_rev_repo
        FOREIGN KEY (pull_request_revision_id, repository_id)
        REFERENCES pull_request_revisions (id, repository_id)
        ON DELETE CASCADE;

CREATE INDEX idx_pr_files_change_set_order
    ON pull_request_files (change_set_id, file_index);

CREATE INDEX idx_pr_files_repo_path
    ON pull_request_files (repository_id, pull_request_revision_id, file_path);

CREATE TABLE pull_request_file_hunks (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id           UUID NOT NULL,
    change_set_id           UUID NOT NULL,
    pull_request_file_id    UUID NOT NULL,
    hunk_index              INTEGER NOT NULL CHECK (hunk_index >= 0),
    hunk_key                VARCHAR(64) NOT NULL,
    old_start_line          INTEGER NOT NULL CHECK (old_start_line >= 0),
    old_line_count          INTEGER NOT NULL CHECK (old_line_count >= 0),
    new_start_line          INTEGER NOT NULL CHECK (new_start_line >= 0),
    new_line_count          INTEGER NOT NULL CHECK (new_line_count >= 0),
    hunk_header             VARCHAR(255) NOT NULL,
    patch_excerpt           TEXT NOT NULL,
    patch_bytes             INTEGER NOT NULL CHECK (patch_bytes >= 0),
    old_missing_eof_newline BOOLEAN NOT NULL DEFAULT false,
    new_missing_eof_newline BOOLEAN NOT NULL DEFAULT false,
    truncated               BOOLEAN NOT NULL DEFAULT false,
    truncation_reason       VARCHAR(64) NULL,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_pr_file_hunks_file_order UNIQUE (pull_request_file_id, hunk_index),
    CONSTRAINT uq_pr_file_hunks_file_key UNIQUE (pull_request_file_id, hunk_key),
    CONSTRAINT fk_pr_file_hunks_file_repo
        FOREIGN KEY (pull_request_file_id, repository_id)
        REFERENCES pull_request_files (id, repository_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_pr_file_hunks_file_change_set
        FOREIGN KEY (pull_request_file_id, change_set_id)
        REFERENCES pull_request_files (id, change_set_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_pr_file_hunks_change_set_repo
        FOREIGN KEY (change_set_id, repository_id)
        REFERENCES pull_request_change_sets (id, repository_id)
        ON DELETE CASCADE
);

CREATE INDEX idx_pr_file_hunks_change_set
    ON pull_request_file_hunks (change_set_id, pull_request_file_id, hunk_index);
