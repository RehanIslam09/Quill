package dev.quill.backend.persistence.jdbc;

import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.RepositorySummaryDto;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Efficient SQL-aggregated read repository for connected repositories and their
 * latest snapshot code-intelligence statistics.
 */
@Repository
public class RepositoryReadJdbcRepository {

    public static final int MAX_PAGE_SIZE = 100;

    private final JdbcTemplate jdbcTemplate;

    public RepositoryReadJdbcRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional(readOnly = true)
    public PagedResponse<RepositorySummaryDto> listRepositories(int page, int size, String query) {
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }

        String normalizedQuery = (query == null || query.isBlank()) ? null : "%" + query.trim() + "%";
        int offset = page * size;

        String sql = """
                WITH latest_versions AS (
                    SELECT DISTINCT ON (rv.repository_id)
                           rv.id,
                           rv.repository_id,
                           rv.commit_sha,
                           rv.index_status,
                           rv.indexed_at,
                           rv.created_at
                    FROM repository_versions rv
                    ORDER BY rv.repository_id, rv.created_at DESC, rv.id DESC
                ),
                last_ready AS (
                    SELECT rv.repository_id,
                           MAX(COALESCE(rv.indexed_at, rv.created_at)) AS last_ready_at
                    FROM repository_versions rv
                    WHERE rv.index_status = 'READY'
                    GROUP BY rv.repository_id
                ),
                file_stats AS (
                    SELECT f.repository_version_id,
                           COUNT(*) AS file_count,
                           COUNT(*) FILTER (WHERE UPPER(f.language) = 'JAVA') AS java_file_count
                    FROM files f
                    JOIN latest_versions lv ON lv.id = f.repository_version_id
                    GROUP BY f.repository_version_id
                ),
                symbol_stats AS (
                    SELECT s.repository_version_id,
                           COUNT(*) AS symbol_count
                    FROM symbols s
                    JOIN latest_versions lv ON lv.id = s.repository_version_id
                    GROUP BY s.repository_version_id
                ),
                ref_stats AS (
                    SELECT sr.repository_version_id,
                           COUNT(*) AS reference_count,
                           COUNT(*) FILTER (WHERE sr.resolution_status = 'RESOLVED') AS resolved_count,
                           COUNT(*) FILTER (WHERE sr.resolution_status = 'UNRESOLVED') AS unresolved_count,
                           COUNT(*) FILTER (WHERE sr.resolution_status = 'AMBIGUOUS') AS ambiguous_count,
                           COUNT(*) FILTER (WHERE sr.resolution_status = 'EXTERNAL') AS external_count,
                           COUNT(*) FILTER (WHERE sr.resolution_status = 'UNSUPPORTED') AS unsupported_count
                    FROM symbol_references sr
                    JOIN latest_versions lv ON lv.id = sr.repository_version_id
                    GROUP BY sr.repository_version_id
                )
                SELECT r.id,
                       r.full_name,
                       r.owner,
                       r.name,
                       r.default_branch,
                       r.primary_language,
                       r.status AS repository_status,
                       lv.id AS latest_version_id,
                       lv.commit_sha AS latest_commit_sha,
                       lv.index_status AS latest_index_status,
                       COALESCE(lv.indexed_at, lr.last_ready_at) AS last_indexed_at,
                       COALESCE(fs.file_count, 0) AS file_count,
                       COALESCE(fs.java_file_count, 0) AS java_file_count,
                       COALESCE(ss.symbol_count, 0) AS symbol_count,
                       COALESCE(rs.reference_count, 0) AS reference_count,
                       COALESCE(rs.resolved_count, 0) AS resolved_count,
                       COALESCE(rs.unresolved_count, 0) AS unresolved_count,
                       COALESCE(rs.ambiguous_count, 0) AS ambiguous_count,
                       COALESCE(rs.external_count, 0) AS external_count,
                       COALESCE(rs.unsupported_count, 0) AS unsupported_count,
                       COUNT(*) OVER() AS total_items
                FROM repositories r
                LEFT JOIN latest_versions lv ON lv.repository_id = r.id
                LEFT JOIN last_ready lr ON lr.repository_id = r.id
                LEFT JOIN file_stats fs ON fs.repository_version_id = lv.id
                LEFT JOIN symbol_stats ss ON ss.repository_version_id = lv.id
                LEFT JOIN ref_stats rs ON rs.repository_version_id = lv.id
                WHERE r.status <> 'PENDING_DELETE'
                  AND (?::text IS NULL OR r.full_name ILIKE ? OR r.name ILIKE ? OR r.owner ILIKE ?)
                ORDER BY COALESCE(lv.indexed_at, lv.created_at, r.updated_at) DESC,
                         r.full_name ASC,
                         r.id ASC
                LIMIT ? OFFSET ?
                """;

        long[] totalItemsHolder = {0L};
        List<RepositorySummaryDto> items = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    totalItemsHolder[0] = rs.getLong("total_items");
                    Timestamp ts = rs.getTimestamp("last_indexed_at");
                    Instant lastIndexedAt = ts != null ? ts.toInstant() : null;
                    return new RepositorySummaryDto(
                            rs.getObject("id", UUID.class),
                            rs.getString("full_name"),
                            rs.getString("owner"),
                            rs.getString("name"),
                            rs.getString("default_branch"),
                            rs.getString("primary_language"),
                            rs.getString("repository_status"),
                            rs.getObject("latest_version_id", UUID.class),
                            rs.getString("latest_commit_sha"),
                            rs.getString("latest_index_status"),
                            lastIndexedAt,
                            rs.getLong("file_count"),
                            rs.getLong("java_file_count"),
                            rs.getLong("symbol_count"),
                            rs.getLong("reference_count"),
                            rs.getLong("resolved_count"),
                            rs.getLong("unresolved_count"),
                            rs.getLong("ambiguous_count"),
                            rs.getLong("external_count"),
                            rs.getLong("unsupported_count"));
                },
                normalizedQuery,
                normalizedQuery,
                normalizedQuery,
                normalizedQuery,
                size,
                offset);

        long totalItems = totalItemsHolder[0];
        if (items.isEmpty() && offset > 0) {
            Long exactCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM repositories r WHERE r.status <> 'PENDING_DELETE' "
                            + "AND (?::text IS NULL OR r.full_name ILIKE ? OR r.name ILIKE ? OR r.owner ILIKE ?)",
                    Long.class,
                    normalizedQuery,
                    normalizedQuery,
                    normalizedQuery,
                    normalizedQuery);
            totalItems = exactCount != null ? exactCount : 0L;
        }
        int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + size - 1) / size);
        return new PagedResponse<>(items, page, size, totalItems, totalPages);
    }
}
