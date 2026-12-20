# MVP Data Model (Final — Phase 1C.2)

> **Status:** Phase 1C.2 — Migration Readiness Audit (Design Only; No migrations or entities created)

The final MVP data model consists of **19 PostgreSQL tables** with full cross-repository and cross-version composite foreign-key isolation.

---

## Mermaid Entity-Relationship Diagram

```mermaid
erDiagram
    users ||--o{ github_installations : installs
    users ||--o{ repository_connections : connects
    github_installations ||--o{ repositories : hosts
    repositories ||--o{ repository_connections : authorizes
    repositories ||--o{ repository_branches : tracks
    repositories ||--o{ repository_versions : snapshots
    repositories ||--o{ webhook_deliveries : receives
    repositories ||--o{ pull_requests : tracks
    repositories ||--o{ pull_request_revisions : scopes
    repositories ||--o{ analysis_jobs : schedules

    repository_versions ||--o{ repository_branches : referenced_by
    repository_versions ||--o{ files : contains
    files ||--o{ symbols : defines
    files ||--o{ code_chunks : splits_into
    symbols ||--o{ symbols : parent_of
    symbols ||--o{ dependency_edges : source_of
    symbols ||--o{ dependency_edges : target_of
    symbols ||--o{ code_chunks : anchors
    embedding_models ||--o{ code_embeddings : configures
    code_chunks ||--o{ code_embeddings : embeds_as

    pull_requests ||--o{ pull_request_revisions : snapshots
    pull_request_revisions ||--o{ pull_request_files : modifies
    pull_request_revisions ||--o{ analysis_jobs : triggers
    webhook_deliveries ||--o{ analysis_jobs : initiates
    analysis_jobs ||--o{ review_findings : produces
    pull_request_revisions ||--o{ review_findings : receives
    review_findings ||--o{ finding_evidence : backed_by
```

---

## Key Structural Additions in Phase 1C.2
- **`embedding_models`**: Centralizes `provider`, `model_name`, `model_version`, `dimension`, and atomic `status` (`BUILDING` | `ACTIVE` | `RETIRED`) with a single-active-row partial unique index.
- **Cross-Repository Composite FKs**: `repository_id` is included in `pull_request_revisions`, `review_findings`, and `finding_evidence` so branches, PR revisions, jobs, findings, and evidence can never link across unrelated repositories.
