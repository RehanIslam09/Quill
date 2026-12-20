package dev.quill.backend.persistence.jdbc;

import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.PullRequestDetailDto;
import dev.quill.backend.api.dto.PullRequestDetailDto.AnalysisJobInfo;
import dev.quill.backend.api.dto.PullRequestDetailDto.RepositorySnapshotInfo;
import dev.quill.backend.api.dto.PullRequestDetailDto.ReviewFindingInfo;
import dev.quill.backend.api.dto.PullRequestDetailDto.RevisionInfo;
import dev.quill.backend.api.dto.PullRequestSummaryDto;
import dev.quill.backend.common.ResourceNotFoundException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only JDBC repository for persisted pull requests, revisions, analysis jobs,
 * and review findings.
 */
@Repository
public class PullRequestReadJdbcRepository {

    public static final int MAX_PAGE_SIZE = 100;

    private final JdbcTemplate jdbcTemplate;

    public PullRequestReadJdbcRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional(readOnly = true)
    public PagedResponse<PullRequestSummaryDto> listPullRequests(int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        int offset = page * size;

        String sql = """
                WITH latest_jobs AS (
                    SELECT DISTINCT ON (aj.pull_request_revision_id)
                           aj.pull_request_revision_id,
                           aj.status
                    FROM analysis_jobs aj
                    WHERE aj.pull_request_revision_id IS NOT NULL
                    ORDER BY aj.pull_request_revision_id, aj.created_at DESC, aj.id DESC
                ),
                finding_counts AS (
                    SELECT rf.pull_request_revision_id,
                           COUNT(*) AS findings_count
                    FROM review_findings rf
                    GROUP BY rf.pull_request_revision_id
                )
                SELECT pr.id,
                       pr.repository_id,
                       r.full_name AS repository_full_name,
                       pr.github_pr_number,
                       pr.title,
                       pr.author,
                       pr.base_branch,
                       pr.head_branch,
                       pr.state,
                       lj.status AS latest_analysis_status,
                       COALESCE(fc.findings_count, 0) AS findings_count,
                       pr.updated_at,
                       COUNT(*) OVER() AS total_items
                FROM pull_requests pr
                JOIN repositories r ON r.id = pr.repository_id
                LEFT JOIN latest_jobs lj ON lj.pull_request_revision_id = pr.latest_revision_id
                LEFT JOIN finding_counts fc ON fc.pull_request_revision_id = pr.latest_revision_id
                ORDER BY pr.updated_at DESC, pr.id ASC
                LIMIT ? OFFSET ?
                """;

        long[] totalItemsHolder = {0L};
        List<PullRequestSummaryDto> items = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    totalItemsHolder[0] = rs.getLong("total_items");
                    return new PullRequestSummaryDto(
                            rs.getObject("id", UUID.class),
                            rs.getObject("repository_id", UUID.class),
                            rs.getString("repository_full_name"),
                            rs.getInt("github_pr_number"),
                            rs.getString("title"),
                            rs.getString("author"),
                            rs.getString("base_branch"),
                            rs.getString("head_branch"),
                            rs.getString("state"),
                            rs.getString("latest_analysis_status"),
                            rs.getLong("findings_count"),
                            toInstant(rs.getTimestamp("updated_at")));
                },
                size,
                offset);

        long totalItems = totalItemsHolder[0];
        if (items.isEmpty() && offset > 0) {
            Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pull_requests", Long.class);
            totalItems = count != null ? count : 0L;
        }
        int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + size - 1) / size);
        return new PagedResponse<>(items, page, size, totalItems, totalPages);
    }

    @Transactional(readOnly = true)
    public PullRequestDetailDto getPullRequestDetail(UUID pullRequestId) {
        Objects.requireNonNull(pullRequestId, "pullRequestId must not be null");

        List<PrRow> rows = jdbcTemplate.query("""
                SELECT pr.id,
                       pr.repository_id,
                       r.full_name AS repository_full_name,
                       pr.github_pr_number,
                       pr.title,
                       pr.author,
                       pr.base_branch,
                       pr.head_branch,
                       pr.state,
                       pr.latest_revision_id,
                       pr.updated_at,
                       rev.revision_number,
                       rev.base_sha,
                       rev.head_sha,
                       rev.created_at AS rev_created_at
                FROM pull_requests pr
                JOIN repositories r ON r.id = pr.repository_id
                LEFT JOIN pull_request_revisions rev ON rev.id = pr.latest_revision_id
                WHERE pr.id = ?
                """,
                (rs, rowNum) -> new PrRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("repository_id", UUID.class),
                        rs.getString("repository_full_name"),
                        rs.getInt("github_pr_number"),
                        rs.getString("title"),
                        rs.getString("author"),
                        rs.getString("base_branch"),
                        rs.getString("head_branch"),
                        rs.getString("state"),
                        rs.getObject("latest_revision_id", UUID.class),
                        toInstant(rs.getTimestamp("updated_at")),
                        (Integer) rs.getObject("revision_number"),
                        rs.getString("base_sha"),
                        rs.getString("head_sha"),
                        toInstant(rs.getTimestamp("rev_created_at"))),
                pullRequestId);

        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Pull request not found: " + pullRequestId);
        }
        PrRow row = rows.get(0);

        RevisionInfo revision = row.latestRevisionId() != null && row.revisionNumber() != null
                ? new RevisionInfo(
                        row.latestRevisionId(),
                        row.revisionNumber(),
                        row.baseSha(),
                        row.headSha(),
                        row.revCreatedAt())
                : null;

        AnalysisJobInfo job = null;
        UUID versionId = null;
        if (row.latestRevisionId() != null) {
            List<JobRow> jobs = jdbcTemplate.query("""
                    SELECT id, job_type, status, attempt_count, max_attempts, error_message,
                           started_at, completed_at, created_at, repository_version_id
                    FROM analysis_jobs
                    WHERE pull_request_revision_id = ?
                    ORDER BY created_at DESC, id DESC
                    LIMIT 1
                    """,
                    (rs, rowNum) -> new JobRow(
                            new AnalysisJobInfo(
                                    rs.getObject("id", UUID.class),
                                    rs.getString("job_type"),
                                    rs.getString("status"),
                                    rs.getInt("attempt_count"),
                                    rs.getInt("max_attempts"),
                                    rs.getString("error_message"),
                                    toInstant(rs.getTimestamp("started_at")),
                                    toInstant(rs.getTimestamp("completed_at")),
                                    toInstant(rs.getTimestamp("created_at"))),
                            rs.getObject("repository_version_id", UUID.class)),
                    row.latestRevisionId());
            if (!jobs.isEmpty()) {
                job = jobs.get(0).job();
                versionId = jobs.get(0).repositoryVersionId();
            }
        }

        RepositorySnapshotInfo snapshot = versionId != null ? loadSnapshot(versionId) : null;
        List<ReviewFindingInfo> findings = row.latestRevisionId() != null
                ? loadFindings(row.latestRevisionId())
                : List.of();

        var summary = new PullRequestSummaryDto(
                row.id(),
                row.repositoryId(),
                row.repositoryFullName(),
                row.githubPrNumber(),
                row.title(),
                row.author(),
                row.baseBranch(),
                row.headBranch(),
                row.state(),
                job != null ? job.status() : null,
                findings.size(),
                row.updatedAt());

        return new PullRequestDetailDto(summary, revision, job, snapshot, findings);
    }

    private RepositorySnapshotInfo loadSnapshot(UUID versionId) {
        List<RepositorySnapshotInfo> list = jdbcTemplate.query("""
                SELECT rv.id,
                       rv.commit_sha,
                       rv.index_status,
                       (SELECT COUNT(*) FROM files f WHERE f.repository_version_id = rv.id) AS file_count,
                       (SELECT COUNT(*) FROM symbols s WHERE s.repository_version_id = rv.id) AS symbol_count,
                       (SELECT COUNT(*) FROM symbol_references sr
                        WHERE sr.repository_version_id = rv.id) AS ref_count,
                       (SELECT COUNT(*) FROM symbol_references sr
                        WHERE sr.repository_version_id = rv.id
                          AND sr.resolution_status = 'RESOLVED') AS resolved_count,
                       (SELECT COUNT(*) FROM symbol_references sr
                        WHERE sr.repository_version_id = rv.id
                          AND sr.resolution_status = 'UNRESOLVED') AS unresolved_count,
                       (SELECT COUNT(*) FROM symbol_references sr
                        WHERE sr.repository_version_id = rv.id
                          AND sr.resolution_status = 'AMBIGUOUS') AS ambiguous_count
                FROM repository_versions rv
                WHERE rv.id = ?
                """,
                (rs, rowNum) -> new RepositorySnapshotInfo(
                        rs.getObject("id", UUID.class),
                        rs.getString("commit_sha"),
                        rs.getString("index_status"),
                        rs.getLong("file_count"),
                        rs.getLong("symbol_count"),
                        rs.getLong("ref_count"),
                        rs.getLong("resolved_count"),
                        rs.getLong("unresolved_count"),
                        rs.getLong("ambiguous_count")),
                versionId);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<ReviewFindingInfo> loadFindings(UUID revisionId) {
        return jdbcTemplate.query("""
                SELECT rf.id, rf.severity, rf.source, rf.category, f.file_path,
                       rf.start_line, rf.end_line, rf.title, rf.explanation,
                       rf.suggested_fix, rf.confidence
                FROM review_findings rf
                JOIN files f ON f.id = rf.file_id
                WHERE rf.pull_request_revision_id = ?
                ORDER BY rf.created_at ASC, rf.id ASC
                """,
                (rs, rowNum) -> {
                    Number conf = (Number) rs.getObject("confidence");
                    return new ReviewFindingInfo(
                            rs.getObject("id", UUID.class),
                            rs.getString("severity"),
                            rs.getString("source"),
                            rs.getString("category"),
                            rs.getString("file_path"),
                            rs.getInt("start_line"),
                            rs.getInt("end_line"),
                            rs.getString("title"),
                            rs.getString("explanation"),
                            rs.getString("suggested_fix"),
                            conf != null ? conf.doubleValue() : null);
                },
                revisionId);
    }

    private static Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : null;
    }

    private record PrRow(
            UUID id,
            UUID repositoryId,
            String repositoryFullName,
            int githubPrNumber,
            String title,
            String author,
            String baseBranch,
            String headBranch,
            String state,
            UUID latestRevisionId,
            Instant updatedAt,
            Integer revisionNumber,
            String baseSha,
            String headSha,
            Instant revCreatedAt) {
    }

    private record JobRow(AnalysisJobInfo job, UUID repositoryVersionId) {
    }
}
