-- ==============================================================================
-- V9: PR Change Set Hardening (Recursive Merge-Base Strategy, Limit Fingerprint,
--     and Historical PARTIAL Preservation)
-- ==============================================================================

ALTER TABLE pull_request_change_sets
    ADD COLUMN merge_base_strategy VARCHAR(32) NOT NULL DEFAULT 'SINGLE_LCA'
        CHECK (merge_base_strategy IN ('IDENTICAL_COMMIT', 'SINGLE_LCA', 'RECURSIVE_VIRTUAL_BASE')),
    ADD COLUMN limits_fingerprint VARCHAR(64) NOT NULL DEFAULT 'legacy-v8',
    ADD COLUMN supersedes_change_set_id UUID NULL,
    DROP CONSTRAINT uq_pr_change_sets_rev_merge_algo,
    ADD CONSTRAINT uq_pr_change_sets_rev_merge_algo_limits
        UNIQUE (pull_request_revision_id, merge_base_sha, algorithm_version, limits_fingerprint),
    ADD CONSTRAINT fk_pr_change_sets_supersedes
        FOREIGN KEY (supersedes_change_set_id, pull_request_revision_id)
        REFERENCES pull_request_change_sets (id, pull_request_revision_id)
        ON DELETE SET NULL (supersedes_change_set_id);

-- Enforce at most one canonical COMPLETED change set per revision/merge-base/algorithm while preserving
-- historical PARTIAL change sets computed under tighter prior limit configurations.
CREATE UNIQUE INDEX uq_pr_change_sets_single_completed
    ON pull_request_change_sets (pull_request_revision_id, merge_base_sha, algorithm_version)
    WHERE status = 'COMPLETED';

CREATE INDEX idx_pr_change_sets_supersedes
    ON pull_request_change_sets (supersedes_change_set_id)
    WHERE supersedes_change_set_id IS NOT NULL;
