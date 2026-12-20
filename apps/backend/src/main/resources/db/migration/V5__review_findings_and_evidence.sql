-- ==============================================================================
-- V5: Review Findings and Grounded Finding Evidence
-- ==============================================================================

CREATE TABLE review_findings (
    id                              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id                   UUID NOT NULL,
    pull_request_revision_id        UUID NOT NULL,
    analysis_job_id                 UUID NOT NULL,
    analyzed_repository_version_id  UUID NOT NULL,
    symbol_id                       UUID NULL,
    source                          VARCHAR(32) NOT NULL CHECK (source IN ('DETERMINISTIC', 'AI_REASONING')),
    severity                        VARCHAR(32) NOT NULL CHECK (severity IN ('CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO')),
    category                        VARCHAR(64) NOT NULL,
    file_path                       TEXT NOT NULL,
    start_line                      INTEGER NOT NULL CHECK (start_line >= 1),
    end_line                        INTEGER NOT NULL CHECK (end_line >= start_line),
    confidence                      REAL NOT NULL CHECK (confidence >= 0.0 AND confidence <= 1.0),
    title                           TEXT NOT NULL,
    body                            TEXT NOT NULL,
    suggested_fix                   TEXT NULL,
    published_to_github             BOOLEAN NOT NULL DEFAULT false,
    created_at                      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_review_findings_id_repo UNIQUE (id, repository_id),
    CONSTRAINT fk_review_findings_pr_revision_repo
        FOREIGN KEY (pull_request_revision_id, repository_id)
        REFERENCES pull_request_revisions (id, repository_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_review_findings_job_pr_revision
        FOREIGN KEY (analysis_job_id, pull_request_revision_id)
        REFERENCES analysis_jobs (id, pull_request_revision_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_review_findings_analyzed_version_repo
        FOREIGN KEY (analyzed_repository_version_id, repository_id)
        REFERENCES repository_versions (id, repository_id)
        ON DELETE RESTRICT,
    CONSTRAINT fk_review_findings_symbol_version
        FOREIGN KEY (symbol_id, analyzed_repository_version_id)
        REFERENCES symbols (id, repository_version_id)
        ON DELETE SET NULL (symbol_id)
);

CREATE INDEX idx_review_findings_revision_severity ON review_findings (pull_request_revision_id, severity);
CREATE INDEX idx_review_findings_job_id ON review_findings (analysis_job_id);

CREATE TABLE finding_evidence (
    id                              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id                   UUID NOT NULL,
    finding_id                      UUID NOT NULL,
    evidence_repository_version_id  UUID NOT NULL,
    symbol_id                       UUID NULL,
    file_path                       TEXT NOT NULL,
    start_line                      INTEGER NOT NULL CHECK (start_line >= 1),
    end_line                        INTEGER NOT NULL CHECK (end_line >= start_line),
    excerpt                         TEXT NOT NULL,
    evidence_type                   VARCHAR(32) NOT NULL CHECK (
                                        evidence_type IN ('DIFF_HUNK', 'CALLER', 'CALLEE', 'CONTRACT', 'TEST_GAP')
                                    ),
    created_at                      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_finding_evidence_finding_repo
        FOREIGN KEY (finding_id, repository_id)
        REFERENCES review_findings (id, repository_id)
        ON DELETE CASCADE,
    CONSTRAINT fk_finding_evidence_version_repo
        FOREIGN KEY (evidence_repository_version_id, repository_id)
        REFERENCES repository_versions (id, repository_id)
        ON DELETE RESTRICT,
    CONSTRAINT fk_finding_evidence_symbol_version
        FOREIGN KEY (symbol_id, evidence_repository_version_id)
        REFERENCES symbols (id, repository_version_id)
        ON DELETE SET NULL (symbol_id)
);

CREATE INDEX idx_finding_evidence_finding_id ON finding_evidence (finding_id);
