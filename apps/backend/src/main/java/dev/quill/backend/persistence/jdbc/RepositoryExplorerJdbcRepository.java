package dev.quill.backend.persistence.jdbc;

import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.RepositoryDetailDto;
import dev.quill.backend.api.dto.RepositoryFileDetailDto;
import dev.quill.backend.api.dto.RepositoryFileDto;
import dev.quill.backend.api.dto.RepositoryVersionDto;
import dev.quill.backend.api.dto.RepositoryVersionDto.VersionAnalysisJobInfo;
import dev.quill.backend.api.dto.SourceSpanDto;
import dev.quill.backend.api.dto.SymbolDependenciesDto;
import dev.quill.backend.api.dto.SymbolDependenciesDto.EdgeEvidenceSpanDto;
import dev.quill.backend.api.dto.SymbolDependenciesDto.SymbolDependencyEdgeDto;
import dev.quill.backend.api.dto.SymbolDetailDto;
import dev.quill.backend.api.dto.SymbolRefEndpointDto;
import dev.quill.backend.api.dto.SymbolReferenceDto;
import dev.quill.backend.api.dto.SymbolReferenceSummaryDto;
import dev.quill.backend.api.dto.SymbolReferenceSummaryDto.DirectionReferenceCounts;
import dev.quill.backend.api.dto.SymbolSummaryDto;
import dev.quill.backend.common.ResourceNotFoundException;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only JDBC repository for Quill's version-isolated Repository Intelligence Explorer APIs.
 * Every query enforces explicit {@code repository_id} and {@code repository_version_id} ownership
 * and excludes {@code PENDING_DELETE} repositories.
 */
@Repository
public class RepositoryExplorerJdbcRepository {

    private static final int MAX_EVIDENCE_SPANS_PER_EDGE = 20;

    private final JdbcTemplate jdbcTemplate;

    public RepositoryExplorerJdbcRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional(readOnly = true)
    public RepositoryDetailDto getRepositoryDetail(UUID repositoryId) {
        List<RepositoryDetailDto> rows = jdbcTemplate.query("""
                WITH latest_version AS (
                    SELECT rv.id, rv.repository_id, rv.commit_sha, rv.index_status, rv.indexed_at, rv.created_at
                    FROM repository_versions rv
                    WHERE rv.repository_id = ?
                    ORDER BY rv.created_at DESC, rv.id DESC
                    LIMIT 1
                ),
                last_ready AS (
                    SELECT MAX(COALESCE(rv.indexed_at, rv.created_at)) AS last_ready_at
                    FROM repository_versions rv
                    WHERE rv.repository_id = ?
                      AND rv.index_status = 'READY'
                )
                SELECT r.id,
                       r.owner,
                       r.name,
                       r.full_name,
                       r.is_private,
                       r.default_branch,
                       r.primary_language,
                       r.status AS repository_status,
                       lv.index_status AS latest_index_status,
                       lv.id AS latest_version_id,
                       lv.commit_sha AS latest_commit_sha,
                       COALESCE(lv.indexed_at, lr.last_ready_at) AS last_indexed_at,
                       COALESCE((SELECT COUNT(*) FROM files f WHERE f.repository_version_id = lv.id), 0)
                           AS file_count,
                       COALESCE((SELECT COUNT(*) FROM files f WHERE f.repository_version_id = lv.id
                           AND UPPER(f.language) = 'JAVA'), 0) AS java_file_count,
                       COALESCE((SELECT COUNT(*) FROM symbols s WHERE s.repository_version_id = lv.id), 0)
                           AS symbol_count,
                       COALESCE((SELECT COUNT(*) FROM symbol_references sr
                           WHERE sr.repository_version_id = lv.id), 0) AS reference_count,
                       COALESCE((SELECT COUNT(*) FROM symbol_references sr
                           WHERE sr.repository_version_id = lv.id AND sr.resolution_status = 'RESOLVED'), 0)
                           AS resolved_count,
                       COALESCE((SELECT COUNT(*) FROM symbol_references sr
                           WHERE sr.repository_version_id = lv.id AND sr.resolution_status = 'UNRESOLVED'), 0)
                           AS unresolved_count,
                       COALESCE((SELECT COUNT(*) FROM symbol_references sr
                           WHERE sr.repository_version_id = lv.id AND sr.resolution_status = 'AMBIGUOUS'), 0)
                           AS ambiguous_count,
                       COALESCE((SELECT COUNT(*) FROM symbol_references sr
                           WHERE sr.repository_version_id = lv.id AND sr.resolution_status = 'EXTERNAL'), 0)
                           AS external_count,
                       COALESCE((SELECT COUNT(*) FROM symbol_references sr
                           WHERE sr.repository_version_id = lv.id AND sr.resolution_status = 'UNSUPPORTED'), 0)
                           AS unsupported_count,
                       COALESCE((SELECT COUNT(*) FROM dependency_edges de
                           WHERE de.repository_version_id = lv.id), 0) AS edge_count
                FROM repositories r
                LEFT JOIN latest_version lv ON lv.repository_id = r.id
                LEFT JOIN last_ready lr ON true
                WHERE r.id = ?
                  AND r.status <> 'PENDING_DELETE'
                """,
                (rs, rowNum) -> new RepositoryDetailDto(
                        rs.getObject("id", UUID.class),
                        rs.getString("owner"),
                        rs.getString("name"),
                        rs.getString("full_name"),
                        rs.getBoolean("is_private"),
                        rs.getString("default_branch"),
                        rs.getString("primary_language"),
                        rs.getString("repository_status"),
                        rs.getString("latest_index_status"),
                        rs.getObject("latest_version_id", UUID.class),
                        rs.getString("latest_commit_sha"),
                        toInstant(rs.getTimestamp("last_indexed_at")),
                        rs.getLong("file_count"),
                        rs.getLong("java_file_count"),
                        rs.getLong("symbol_count"),
                        rs.getLong("reference_count"),
                        rs.getLong("resolved_count"),
                        rs.getLong("unresolved_count"),
                        rs.getLong("ambiguous_count"),
                        rs.getLong("external_count"),
                        rs.getLong("unsupported_count"),
                        rs.getLong("edge_count")),
                repositoryId, repositoryId, repositoryId);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Repository not found: " + repositoryId);
        }
        return rows.get(0);
    }

    @Transactional(readOnly = true)
    public PagedResponse<RepositoryVersionDto> listVersions(UUID repositoryId, int page, int size) {
        requireActiveRepository(repositoryId);
        int offset = page * size;
        long[] totalItemsHolder = {0L};

        List<RepositoryVersionDto> items = jdbcTemplate.query("""
                WITH paged_versions AS (
                    SELECT rv.id,
                           rv.repository_id,
                           rv.commit_sha,
                           rv.index_status,
                           rv.created_at,
                           rv.indexed_at,
                           COUNT(*) OVER() AS total_items
                    FROM repository_versions rv
                    WHERE rv.repository_id = ?
                    ORDER BY rv.created_at DESC, rv.id DESC
                    LIMIT ? OFFSET ?
                ),
                file_stats AS (
                    SELECT f.repository_version_id,
                           COUNT(*) AS file_count,
                           COUNT(*) FILTER (WHERE UPPER(f.language) = 'JAVA') AS java_file_count
                    FROM files f
                    JOIN paged_versions pv ON pv.id = f.repository_version_id
                    GROUP BY f.repository_version_id
                ),
                symbol_stats AS (
                    SELECT s.repository_version_id, COUNT(*) AS symbol_count
                    FROM symbols s
                    JOIN paged_versions pv ON pv.id = s.repository_version_id
                    GROUP BY s.repository_version_id
                ),
                ref_stats AS (
                    SELECT sr.repository_version_id, COUNT(*) AS reference_count
                    FROM symbol_references sr
                    JOIN paged_versions pv ON pv.id = sr.repository_version_id
                    GROUP BY sr.repository_version_id
                ),
                edge_stats AS (
                    SELECT de.repository_version_id, COUNT(*) AS edge_count
                    FROM dependency_edges de
                    JOIN paged_versions pv ON pv.id = de.repository_version_id
                    GROUP BY de.repository_version_id
                ),
                latest_jobs AS (
                    SELECT DISTINCT ON (aj.repository_version_id)
                           aj.repository_version_id,
                           aj.id AS job_id,
                           aj.job_type,
                           aj.status,
                           aj.attempt_count,
                           aj.max_attempts,
                           aj.error_message,
                           aj.started_at,
                           aj.completed_at,
                           aj.created_at AS job_created_at
                    FROM analysis_jobs aj
                    JOIN paged_versions pv ON pv.id = aj.repository_version_id
                    WHERE aj.repository_id = ?
                    ORDER BY aj.repository_version_id, aj.created_at DESC, aj.id DESC
                )
                SELECT pv.id,
                       pv.repository_id,
                       pv.commit_sha,
                       pv.index_status,
                       pv.created_at,
                       pv.indexed_at,
                       pv.total_items,
                       COALESCE(fs.file_count, 0) AS file_count,
                       COALESCE(fs.java_file_count, 0) AS java_file_count,
                       COALESCE(ss.symbol_count, 0) AS symbol_count,
                       COALESCE(rs.reference_count, 0) AS reference_count,
                       COALESCE(es.edge_count, 0) AS edge_count,
                       lj.job_id,
                       lj.job_type,
                       lj.status AS job_status,
                       lj.attempt_count,
                       lj.max_attempts,
                       lj.error_message,
                       lj.started_at,
                       lj.completed_at,
                       lj.job_created_at
                FROM paged_versions pv
                LEFT JOIN file_stats fs ON fs.repository_version_id = pv.id
                LEFT JOIN symbol_stats ss ON ss.repository_version_id = pv.id
                LEFT JOIN ref_stats rs ON rs.repository_version_id = pv.id
                LEFT JOIN edge_stats es ON es.repository_version_id = pv.id
                LEFT JOIN latest_jobs lj ON lj.repository_version_id = pv.id
                ORDER BY pv.created_at DESC, pv.id DESC
                """,
                (rs, rowNum) -> {
                    totalItemsHolder[0] = rs.getLong("total_items");
                    UUID jobId = rs.getObject("job_id", UUID.class);
                    VersionAnalysisJobInfo jobInfo = jobId != null
                            ? new VersionAnalysisJobInfo(
                                    jobId,
                                    rs.getString("job_type"),
                                    rs.getString("job_status"),
                                    rs.getInt("attempt_count"),
                                    rs.getInt("max_attempts"),
                                    rs.getString("error_message"),
                                    toInstant(rs.getTimestamp("started_at")),
                                    toInstant(rs.getTimestamp("completed_at")),
                                    toInstant(rs.getTimestamp("job_created_at")))
                            : null;
                    return new RepositoryVersionDto(
                            rs.getObject("id", UUID.class),
                            rs.getObject("repository_id", UUID.class),
                            rs.getString("commit_sha"),
                            rs.getString("index_status"),
                            toInstant(rs.getTimestamp("created_at")),
                            toInstant(rs.getTimestamp("indexed_at")),
                            rs.getLong("file_count"),
                            rs.getLong("java_file_count"),
                            rs.getLong("symbol_count"),
                            rs.getLong("reference_count"),
                            rs.getLong("edge_count"),
                            jobInfo);
                },
                repositoryId, size, offset, repositoryId);

        long totalItems = totalItemsHolder[0];
        if (items.isEmpty() && offset > 0) {
            Long exact = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM repository_versions WHERE repository_id = ?",
                    Long.class,
                    repositoryId);
            totalItems = exact != null ? exact : 0L;
        }
        return toPagedResponse(items, page, size, totalItems);
    }

    @Transactional(readOnly = true)
    public PagedResponse<RepositoryFileDto> listFiles(
            UUID repositoryId,
            UUID versionId,
            int page,
            int size,
            String language,
            Boolean isTest,
            String pathPrefixPattern) {
        requireVersionInRepository(repositoryId, versionId);
        int offset = page * size;
        long[] totalItemsHolder = {0L};

        List<RepositoryFileDto> items = jdbcTemplate.query("""
                WITH paged_files AS (
                    SELECT f.id,
                           f.repository_version_id,
                           f.file_path,
                           f.previous_path,
                           f.language,
                           f.content_hash,
                           f.line_count,
                           f.is_test,
                           f.created_at,
                           COUNT(*) OVER() AS total_items
                    FROM files f
                    WHERE f.repository_version_id = ?
                      AND (?::text IS NULL OR UPPER(f.language) = ?)
                      AND (?::boolean IS NULL OR f.is_test = ?)
                      AND (?::text IS NULL OR f.file_path LIKE ? ESCAPE '\\')
                    ORDER BY f.file_path ASC, f.id ASC
                    LIMIT ? OFFSET ?
                ),
                sym_counts AS (
                    SELECT s.file_id, COUNT(*) AS symbol_count
                    FROM symbols s
                    JOIN paged_files pf ON pf.id = s.file_id
                    WHERE s.repository_version_id = ?
                    GROUP BY s.file_id
                ),
                ref_counts AS (
                    SELECT sr.source_file_id, COUNT(*) AS reference_count
                    FROM symbol_references sr
                    JOIN paged_files pf ON pf.id = sr.source_file_id
                    WHERE sr.repository_version_id = ?
                    GROUP BY sr.source_file_id
                )
                SELECT pf.id,
                       pf.repository_version_id,
                       pf.file_path,
                       pf.previous_path,
                       pf.language,
                       pf.content_hash,
                       pf.line_count,
                       pf.is_test,
                       pf.created_at,
                       pf.total_items,
                       COALESCE(sc.symbol_count, 0) AS symbol_count,
                       COALESCE(rc.reference_count, 0) AS reference_count
                FROM paged_files pf
                LEFT JOIN sym_counts sc ON sc.file_id = pf.id
                LEFT JOIN ref_counts rc ON rc.source_file_id = pf.id
                ORDER BY pf.file_path ASC, pf.id ASC
                """,
                (rs, rowNum) -> {
                    totalItemsHolder[0] = rs.getLong("total_items");
                    return mapFileRow(rs);
                },
                versionId,
                language, language,
                isTest, isTest,
                pathPrefixPattern, pathPrefixPattern,
                size, offset,
                versionId, versionId);

        long totalItems = totalItemsHolder[0];
        if (items.isEmpty() && offset > 0) {
            Long exact = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM files f
                    WHERE f.repository_version_id = ?
                      AND (?::text IS NULL OR UPPER(f.language) = ?)
                      AND (?::boolean IS NULL OR f.is_test = ?)
                      AND (?::text IS NULL OR f.file_path LIKE ? ESCAPE '\\')
                    """,
                    Long.class,
                    versionId,
                    language, language,
                    isTest, isTest,
                    pathPrefixPattern, pathPrefixPattern);
            totalItems = exact != null ? exact : 0L;
        }
        return toPagedResponse(items, page, size, totalItems);
    }

    @Transactional(readOnly = true)
    public RepositoryFileDetailDto getFileDetail(UUID repositoryId, UUID versionId, UUID fileId) {
        requireVersionInRepository(repositoryId, versionId);

        List<RepositoryFileDto> files = jdbcTemplate.query("""
                SELECT f.id,
                       f.repository_version_id,
                       f.file_path,
                       f.previous_path,
                       f.language,
                       f.content_hash,
                       f.line_count,
                       f.is_test,
                       f.created_at,
                       (SELECT COUNT(*) FROM symbols s
                        WHERE s.repository_version_id = f.repository_version_id AND s.file_id = f.id)
                           AS symbol_count,
                       (SELECT COUNT(*) FROM symbol_references sr
                        WHERE sr.repository_version_id = f.repository_version_id AND sr.source_file_id = f.id)
                           AS reference_count
                FROM files f
                WHERE f.id = ?
                  AND f.repository_version_id = ?
                """,
                (rs, rowNum) -> mapFileRow(rs),
                fileId, versionId);
        if (files.isEmpty()) {
            throw new ResourceNotFoundException("File not found: " + fileId);
        }

        Map<String, Long> refStatusCounts = new LinkedHashMap<>();
        jdbcTemplate.query("""
                SELECT sr.resolution_status, COUNT(*) AS cnt
                FROM symbol_references sr
                WHERE sr.repository_version_id = ?
                  AND sr.source_file_id = ?
                GROUP BY sr.resolution_status
                ORDER BY sr.resolution_status ASC
                """,
                rs -> {
                    refStatusCounts.put(rs.getString("resolution_status"), rs.getLong("cnt"));
                },
                versionId, fileId);

        List<SymbolSummaryDto> symbols = jdbcTemplate.query("""
                SELECT s.id,
                       s.repository_version_id,
                       s.file_id,
                       f.file_path,
                       s.parent_symbol_id,
                       p.qualified_name AS parent_qualified_name,
                       s.symbol_key,
                       s.qualified_name,
                       s.simple_name,
                       s.canonical_signature,
                       s.kind,
                       s.visibility,
                       s.modifiers,
                       s.start_line,
                       s.end_line,
                       s.start_byte,
                       s.end_byte,
                       s.is_test,
                       s.extraction_status
                FROM symbols s
                JOIN files f ON f.id = s.file_id AND f.repository_version_id = s.repository_version_id
                LEFT JOIN symbols p
                       ON p.id = s.parent_symbol_id AND p.repository_version_id = s.repository_version_id
                WHERE s.repository_version_id = ?
                  AND s.file_id = ?
                ORDER BY s.start_line ASC, s.start_byte ASC NULLS LAST, s.id ASC
                """,
                (rs, rowNum) -> mapSymbolSummary(rs),
                versionId, fileId);

        return new RepositoryFileDetailDto(files.get(0), refStatusCounts, symbols);
    }

    @Transactional(readOnly = true)
    public PagedResponse<SymbolSummaryDto> listSymbols(
            UUID repositoryId,
            UUID versionId,
            int page,
            int size,
            UUID fileIdFilter,
            String kindFilter,
            String searchPattern) {
        requireVersionInRepository(repositoryId, versionId);
        int offset = page * size;
        long[] totalItemsHolder = {0L};

        List<SymbolSummaryDto> items = jdbcTemplate.query("""
                SELECT s.id,
                       s.repository_version_id,
                       s.file_id,
                       f.file_path,
                       s.parent_symbol_id,
                       p.qualified_name AS parent_qualified_name,
                       s.symbol_key,
                       s.qualified_name,
                       s.simple_name,
                       s.canonical_signature,
                       s.kind,
                       s.visibility,
                       s.modifiers,
                       s.start_line,
                       s.end_line,
                       s.start_byte,
                       s.end_byte,
                       s.is_test,
                       s.extraction_status,
                       COUNT(*) OVER() AS total_items
                FROM symbols s
                JOIN files f ON f.id = s.file_id AND f.repository_version_id = s.repository_version_id
                LEFT JOIN symbols p
                       ON p.id = s.parent_symbol_id AND p.repository_version_id = s.repository_version_id
                WHERE s.repository_version_id = ?
                  AND (?::uuid IS NULL OR s.file_id = ?)
                  AND (?::text IS NULL OR s.kind = ?)
                  AND (?::text IS NULL OR s.qualified_name ILIKE ? ESCAPE '\\'
                       OR s.simple_name ILIKE ? ESCAPE '\\'
                       OR COALESCE(s.canonical_signature, '') ILIKE ? ESCAPE '\\')
                ORDER BY f.file_path ASC, s.start_line ASC, s.start_byte ASC NULLS LAST, s.id ASC
                LIMIT ? OFFSET ?
                """,
                (rs, rowNum) -> {
                    totalItemsHolder[0] = rs.getLong("total_items");
                    return mapSymbolSummary(rs);
                },
                versionId,
                fileIdFilter, fileIdFilter,
                kindFilter, kindFilter,
                searchPattern, searchPattern, searchPattern, searchPattern,
                size, offset);

        long totalItems = totalItemsHolder[0];
        if (items.isEmpty() && offset > 0) {
            Long exact = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM symbols s
                    WHERE s.repository_version_id = ?
                      AND (?::uuid IS NULL OR s.file_id = ?)
                      AND (?::text IS NULL OR s.kind = ?)
                      AND (?::text IS NULL OR s.qualified_name ILIKE ? ESCAPE '\\'
                           OR s.simple_name ILIKE ? ESCAPE '\\'
                           OR COALESCE(s.canonical_signature, '') ILIKE ? ESCAPE '\\')
                    """,
                    Long.class,
                    versionId,
                    fileIdFilter, fileIdFilter,
                    kindFilter, kindFilter,
                    searchPattern, searchPattern, searchPattern, searchPattern);
            totalItems = exact != null ? exact : 0L;
        }
        return toPagedResponse(items, page, size, totalItems);
    }

    @Transactional(readOnly = true)
    public SymbolDetailDto getSymbolDetail(UUID repositoryId, UUID versionId, UUID symbolId) {
        requireVersionInRepository(repositoryId, versionId);
        List<SymbolDetailDto> rows = jdbcTemplate.query("""
                SELECT s.id,
                       s.repository_version_id,
                       s.file_id,
                       f.file_path,
                       s.parent_symbol_id,
                       p.symbol_key AS parent_symbol_key,
                       p.qualified_name AS parent_qualified_name,
                       s.symbol_key,
                       s.identity_version,
                       s.scip_symbol,
                       s.qualified_name,
                       s.simple_name,
                       s.canonical_signature,
                       s.signature,
                       s.kind,
                       s.visibility,
                       s.resolution_source,
                       s.return_type,
                       s.modifiers,
                       s.annotations,
                       s.type_parameters,
                       s.extends_types,
                       s.implements_types,
                       s.throws_types,
                       s.start_line,
                       s.end_line,
                       s.start_byte,
                       s.end_byte,
                       s.is_test,
                       s.extraction_status,
                       s.created_at
                FROM symbols s
                JOIN files f ON f.id = s.file_id AND f.repository_version_id = s.repository_version_id
                LEFT JOIN symbols p
                       ON p.id = s.parent_symbol_id AND p.repository_version_id = s.repository_version_id
                WHERE s.id = ?
                  AND s.repository_version_id = ?
                """,
                (rs, rowNum) -> new SymbolDetailDto(
                        rs.getObject("id", UUID.class),
                        rs.getObject("repository_version_id", UUID.class),
                        rs.getObject("file_id", UUID.class),
                        rs.getString("file_path"),
                        rs.getObject("parent_symbol_id", UUID.class),
                        rs.getString("parent_symbol_key"),
                        rs.getString("parent_qualified_name"),
                        rs.getString("symbol_key"),
                        rs.getString("identity_version"),
                        rs.getString("scip_symbol"),
                        rs.getString("qualified_name"),
                        rs.getString("simple_name"),
                        rs.getString("canonical_signature"),
                        rs.getString("signature"),
                        rs.getString("kind"),
                        rs.getString("visibility"),
                        rs.getString("resolution_source"),
                        rs.getString("return_type"),
                        toStringList(rs.getArray("modifiers")),
                        toStringList(rs.getArray("annotations")),
                        toStringList(rs.getArray("type_parameters")),
                        toStringList(rs.getArray("extends_types")),
                        toStringList(rs.getArray("implements_types")),
                        toStringList(rs.getArray("throws_types")),
                        new SourceSpanDto(
                                rs.getInt("start_line"),
                                rs.getInt("end_line"),
                                (Integer) rs.getObject("start_byte"),
                                (Integer) rs.getObject("end_byte"),
                                null,
                                null),
                        rs.getBoolean("is_test"),
                        rs.getString("extraction_status"),
                        toInstant(rs.getTimestamp("created_at"))),
                symbolId, versionId);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Symbol not found: " + symbolId);
        }
        return rows.get(0);
    }

    @Transactional(readOnly = true)
    public SymbolReferenceSummaryDto getSymbolReferenceSummary(
            UUID repositoryId,
            UUID versionId,
            UUID symbolId) {
        requireSymbolInVersion(repositoryId, versionId, symbolId);

        var outgoingBuilder = new DirectionSummaryAccumulator();
        var incomingBuilder = new DirectionSummaryAccumulator();

        jdbcTemplate.query("""
                SELECT 'OUTGOING' AS direction,
                       sr.resolution_status,
                       sr.reference_kind,
                       sr.resolution_method,
                       COUNT(*) AS cnt
                FROM symbol_references sr
                WHERE sr.repository_version_id = ?
                  AND sr.source_symbol_id = ?
                GROUP BY sr.resolution_status, sr.reference_kind, sr.resolution_method
                UNION ALL
                SELECT 'INCOMING' AS direction,
                       sr.resolution_status,
                       sr.reference_kind,
                       sr.resolution_method,
                       COUNT(*) AS cnt
                FROM symbol_references sr
                WHERE sr.repository_version_id = ?
                  AND sr.target_symbol_id = ?
                GROUP BY sr.resolution_status, sr.reference_kind, sr.resolution_method
                """,
                rs -> {
                    String direction = rs.getString("direction");
                    String status = rs.getString("resolution_status");
                    String kind = rs.getString("reference_kind");
                    String method = rs.getString("resolution_method");
                    long cnt = rs.getLong("cnt");
                    var acc = "OUTGOING".equals(direction) ? outgoingBuilder : incomingBuilder;
                    acc.add(status, kind, method, cnt);
                },
                versionId, symbolId, versionId, symbolId);

        return new SymbolReferenceSummaryDto(
                versionId,
                symbolId,
                outgoingBuilder.build(),
                incomingBuilder.build());
    }

    @Transactional(readOnly = true)
    public PagedResponse<SymbolReferenceDto> listSymbolReferences(
            UUID repositoryId,
            UUID versionId,
            UUID symbolId,
            int page,
            int size,
            String direction,
            String statusFilter,
            String kindFilter) {
        requireSymbolInVersion(repositoryId, versionId, symbolId);
        int offset = page * size;
        long[] totalItemsHolder = {0L};

        List<SymbolReferenceDto> items = jdbcTemplate.query("""
                WITH matched AS (
                    SELECT sr.id,
                           sr.repository_version_id,
                           'OUTGOING' AS direction,
                           sr.reference_key,
                           sr.reference_kind,
                           sr.resolution_status,
                           sr.resolution_method,
                           sr.attribution_status,
                           sr.provenance,
                           sr.source_file_id,
                           sr.source_symbol_id,
                           sr.target_symbol_id,
                           sr.qualifier,
                           sr.candidate_target_name,
                           sr.arity,
                           sr.candidate_target_symbol_keys,
                           sr.external_fqn,
                           sr.diagnostic_code,
                           sr.start_byte,
                           sr.end_byte,
                           sr.start_line,
                           sr.end_line,
                           sr.start_column,
                           sr.end_column,
                           sr.created_at
                    FROM symbol_references sr
                    WHERE (? IN ('ALL', 'OUTGOING'))
                      AND sr.repository_version_id = ?
                      AND sr.source_symbol_id = ?
                      AND (?::text IS NULL OR sr.resolution_status = ?)
                      AND (?::text IS NULL OR sr.reference_kind = ?)
                    UNION ALL
                    SELECT sr.id,
                           sr.repository_version_id,
                           'INCOMING' AS direction,
                           sr.reference_key,
                           sr.reference_kind,
                           sr.resolution_status,
                           sr.resolution_method,
                           sr.attribution_status,
                           sr.provenance,
                           sr.source_file_id,
                           sr.source_symbol_id,
                           sr.target_symbol_id,
                           sr.qualifier,
                           sr.candidate_target_name,
                           sr.arity,
                           sr.candidate_target_symbol_keys,
                           sr.external_fqn,
                           sr.diagnostic_code,
                           sr.start_byte,
                           sr.end_byte,
                           sr.start_line,
                           sr.end_line,
                           sr.start_column,
                           sr.end_column,
                           sr.created_at
                    FROM symbol_references sr
                    WHERE (? IN ('ALL', 'INCOMING'))
                      AND sr.repository_version_id = ?
                      AND sr.target_symbol_id = ?
                      AND (?::text IS NULL OR sr.resolution_status = ?)
                      AND (?::text IS NULL OR sr.reference_kind = ?)
                )
                SELECT m.*,
                       sf.file_path AS source_file_path,
                       ss.symbol_key AS ss_key,
                       ss.qualified_name AS ss_qname,
                       ss.simple_name AS ss_sname,
                       ss.canonical_signature AS ss_sig,
                       ss.kind AS ss_kind,
                       ss.file_id AS ss_file_id,
                       ssf.file_path AS ss_file_path,
                       ss.start_line AS ss_start_line,
                       ss.end_line AS ss_end_line,
                       ts.symbol_key AS ts_key,
                       ts.qualified_name AS ts_qname,
                       ts.simple_name AS ts_sname,
                       ts.canonical_signature AS ts_sig,
                       ts.kind AS ts_kind,
                       ts.file_id AS ts_file_id,
                       tsf.file_path AS ts_file_path,
                       ts.start_line AS ts_start_line,
                       ts.end_line AS ts_end_line,
                       COUNT(*) OVER() AS total_items
                FROM matched m
                JOIN files sf ON sf.id = m.source_file_id AND sf.repository_version_id = m.repository_version_id
                LEFT JOIN symbols ss
                       ON ss.id = m.source_symbol_id AND ss.repository_version_id = m.repository_version_id
                LEFT JOIN files ssf
                       ON ssf.id = ss.file_id AND ssf.repository_version_id = ss.repository_version_id
                LEFT JOIN symbols ts
                       ON ts.id = m.target_symbol_id AND ts.repository_version_id = m.repository_version_id
                LEFT JOIN files tsf
                       ON tsf.id = ts.file_id AND tsf.repository_version_id = ts.repository_version_id
                ORDER BY sf.file_path ASC, m.start_line ASC, m.start_column ASC, m.id ASC, m.direction ASC
                LIMIT ? OFFSET ?
                """,
                (rs, rowNum) -> {
                    totalItemsHolder[0] = rs.getLong("total_items");
                    return mapSymbolReference(rs);
                },
                direction, versionId, symbolId, statusFilter, statusFilter, kindFilter, kindFilter,
                direction, versionId, symbolId, statusFilter, statusFilter, kindFilter, kindFilter,
                size, offset);

        long totalItems = totalItemsHolder[0];
        if (items.isEmpty() && offset > 0) {
            Long exact = jdbcTemplate.queryForObject("""
                    SELECT (
                        CASE WHEN ? IN ('ALL', 'OUTGOING') THEN (
                            SELECT COUNT(*) FROM symbol_references sr
                            WHERE sr.repository_version_id = ?
                              AND sr.source_symbol_id = ?
                              AND (?::text IS NULL OR sr.resolution_status = ?)
                              AND (?::text IS NULL OR sr.reference_kind = ?)
                        ) ELSE 0 END
                        +
                        CASE WHEN ? IN ('ALL', 'INCOMING') THEN (
                            SELECT COUNT(*) FROM symbol_references sr
                            WHERE sr.repository_version_id = ?
                              AND sr.target_symbol_id = ?
                              AND (?::text IS NULL OR sr.resolution_status = ?)
                              AND (?::text IS NULL OR sr.reference_kind = ?)
                        ) ELSE 0 END
                    )
                    """,
                    Long.class,
                    direction, versionId, symbolId, statusFilter, statusFilter, kindFilter, kindFilter,
                    direction, versionId, symbolId, statusFilter, statusFilter, kindFilter, kindFilter);
            totalItems = exact != null ? exact : 0L;
        }
        return toPagedResponse(items, page, size, totalItems);
    }

    @Transactional(readOnly = true)
    public SymbolDependenciesDto getSymbolDependencies(
            UUID repositoryId,
            UUID versionId,
            UUID symbolId,
            String direction,
            String edgeTypeFilter,
            int limitPerDirection) {
        SymbolRefEndpointDto focus = requireSymbolEndpoint(repositoryId, versionId, symbolId);

        int fetchLimit = limitPerDirection + 1;
        List<RawEdge> rawOutgoing = ("ALL".equals(direction) || "OUTGOING".equals(direction))
                ? queryDirectionalEdges(versionId, symbolId, true, edgeTypeFilter, fetchLimit)
                : List.of();
        List<RawEdge> rawIncoming = ("ALL".equals(direction) || "INCOMING".equals(direction))
                ? queryDirectionalEdges(versionId, symbolId, false, edgeTypeFilter, fetchLimit)
                : List.of();

        boolean outgoingTruncated = rawOutgoing.size() > limitPerDirection;
        boolean incomingTruncated = rawIncoming.size() > limitPerDirection;

        List<RawEdge> boundedOutgoing = outgoingTruncated ? rawOutgoing.subList(0, limitPerDirection) : rawOutgoing;
        List<RawEdge> boundedIncoming = incomingTruncated ? rawIncoming.subList(0, limitPerDirection) : rawIncoming;

        List<RawEdge> combined = new ArrayList<>(boundedOutgoing.size() + boundedIncoming.size());
        combined.addAll(boundedOutgoing);
        combined.addAll(boundedIncoming);
        Map<EdgePair, List<EdgeEvidenceSpanDto>> evidenceMap = loadEdgeEvidenceSpans(versionId, combined);

        List<SymbolDependencyEdgeDto> outgoing = boundedOutgoing.stream()
                .map(e -> toEdgeDto(e, evidenceMap))
                .toList();
        List<SymbolDependencyEdgeDto> incoming = boundedIncoming.stream()
                .map(e -> toEdgeDto(e, evidenceMap))
                .toList();

        return new SymbolDependenciesDto(
                versionId,
                symbolId,
                focus,
                limitPerDirection,
                outgoingTruncated,
                incomingTruncated,
                outgoing,
                incoming);
    }

    private List<RawEdge> queryDirectionalEdges(
            UUID versionId,
            UUID symbolId,
            boolean outgoing,
            String edgeTypeFilter,
            int limit) {
        String filterColumn = outgoing ? "de.source_symbol_id" : "de.target_symbol_id";
        String sql = """
                SELECT de.id,
                       de.edge_type,
                       de.provenance,
                       de.confidence,
                       de.weight,
                       ss.id AS ss_id,
                       ss.symbol_key AS ss_key,
                       ss.qualified_name AS ss_qname,
                       ss.simple_name AS ss_sname,
                       ss.canonical_signature AS ss_sig,
                       ss.kind AS ss_kind,
                       ss.file_id AS ss_file_id,
                       ssf.file_path AS ss_file_path,
                       ss.start_line AS ss_start_line,
                       ss.end_line AS ss_end_line,
                       ts.id AS ts_id,
                       ts.symbol_key AS ts_key,
                       ts.qualified_name AS ts_qname,
                       ts.simple_name AS ts_sname,
                       ts.canonical_signature AS ts_sig,
                       ts.kind AS ts_kind,
                       ts.file_id AS ts_file_id,
                       tsf.file_path AS ts_file_path,
                       ts.start_line AS ts_start_line,
                       ts.end_line AS ts_end_line
                FROM dependency_edges de
                JOIN symbols ss
                  ON ss.id = de.source_symbol_id AND ss.repository_version_id = de.repository_version_id
                JOIN files ssf
                  ON ssf.id = ss.file_id AND ssf.repository_version_id = ss.repository_version_id
                JOIN symbols ts
                  ON ts.id = de.target_symbol_id AND ts.repository_version_id = de.repository_version_id
                JOIN files tsf
                  ON tsf.id = ts.file_id AND tsf.repository_version_id = ts.repository_version_id
                WHERE de.repository_version_id = ?
                  AND %s = ?
                  AND (?::text IS NULL OR de.edge_type = ?)
                ORDER BY de.edge_type ASC, de.id ASC
                LIMIT ?
                """.formatted(filterColumn);
        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new RawEdge(
                        rs.getObject("id", UUID.class),
                        rs.getString("edge_type"),
                        rs.getString("provenance"),
                        ((Number) rs.getObject("confidence")).doubleValue(),
                        ((Number) rs.getObject("weight")).doubleValue(),
                        mapEndpoint(rs, "ss"),
                        mapEndpoint(rs, "ts")),
                versionId, symbolId, edgeTypeFilter, edgeTypeFilter, limit);
    }

    private Map<EdgePair, List<EdgeEvidenceSpanDto>> loadEdgeEvidenceSpans(
            UUID versionId,
            List<RawEdge> edges) {
        if (edges.isEmpty()) {
            return Map.of();
        }
        UUID[] sourceIds = edges.stream().map(e -> e.source().id()).distinct().toArray(UUID[]::new);
        UUID[] targetIds = edges.stream().map(e -> e.target().id()).distinct().toArray(UUID[]::new);
        Map<EdgePair, List<EdgeEvidenceSpanDto>> result = new HashMap<>();

        jdbcTemplate.query(con -> {
            var ps = con.prepareStatement("""
                    SELECT sr.id,
                           sr.source_symbol_id,
                           sr.target_symbol_id,
                           sr.reference_kind,
                           sr.resolution_method,
                           sf.file_path AS source_file_path,
                           sr.start_line,
                           sr.end_line,
                           sr.start_column,
                           sr.end_column,
                           sr.candidate_target_name
                    FROM symbol_references sr
                    JOIN files sf
                      ON sf.id = sr.source_file_id AND sf.repository_version_id = sr.repository_version_id
                    WHERE sr.repository_version_id = ?
                      AND sr.resolution_status = 'RESOLVED'
                      AND sr.source_symbol_id = ANY(?)
                      AND sr.target_symbol_id = ANY(?)
                    ORDER BY sf.file_path ASC, sr.start_line ASC, sr.start_column ASC, sr.id ASC
                    """);
            ps.setObject(1, versionId);
            ps.setArray(2, con.createArrayOf("uuid", sourceIds));
            ps.setArray(3, con.createArrayOf("uuid", targetIds));
            return ps;
        }, rs -> {
            UUID srcId = rs.getObject("source_symbol_id", UUID.class);
            UUID dstId = rs.getObject("target_symbol_id", UUID.class);
            EdgePair pair = new EdgePair(srcId, dstId);
            List<EdgeEvidenceSpanDto> spans = result.computeIfAbsent(pair, k -> new ArrayList<>());
            if (spans.size() < MAX_EVIDENCE_SPANS_PER_EDGE) {
                spans.add(new EdgeEvidenceSpanDto(
                        rs.getObject("id", UUID.class),
                        rs.getString("reference_kind"),
                        rs.getString("resolution_method"),
                        rs.getString("source_file_path"),
                        rs.getInt("start_line"),
                        rs.getInt("end_line"),
                        rs.getInt("start_column"),
                        rs.getInt("end_column"),
                        rs.getString("candidate_target_name")));
            }
        });
        return result;
    }

    private static SymbolDependencyEdgeDto toEdgeDto(
            RawEdge edge,
            Map<EdgePair, List<EdgeEvidenceSpanDto>> evidenceMap) {
        List<EdgeEvidenceSpanDto> spans = evidenceMap.getOrDefault(
                new EdgePair(edge.source().id(), edge.target().id()),
                List.of());
        return new SymbolDependencyEdgeDto(
                edge.id(),
                edge.edgeType(),
                edge.provenance(),
                edge.confidence(),
                edge.weight(),
                edge.source(),
                edge.target(),
                spans);
    }

    private void requireActiveRepository(UUID repositoryId) {
        List<UUID> ids = jdbcTemplate.query(
                "SELECT id FROM repositories WHERE id = ? AND status <> 'PENDING_DELETE'",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                repositoryId);
        if (ids.isEmpty()) {
            throw new ResourceNotFoundException("Repository not found: " + repositoryId);
        }
    }

    private void requireVersionInRepository(UUID repositoryId, UUID versionId) {
        List<UUID> ids = jdbcTemplate.query("""
                SELECT rv.id
                FROM repository_versions rv
                JOIN repositories r ON r.id = rv.repository_id
                WHERE rv.id = ?
                  AND rv.repository_id = ?
                  AND r.status <> 'PENDING_DELETE'
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                versionId, repositoryId);
        if (ids.isEmpty()) {
            throw new ResourceNotFoundException("Repository version not found: " + versionId);
        }
    }

    private void requireSymbolInVersion(UUID repositoryId, UUID versionId, UUID symbolId) {
        requireSymbolEndpoint(repositoryId, versionId, symbolId);
    }

    private SymbolRefEndpointDto requireSymbolEndpoint(UUID repositoryId, UUID versionId, UUID symbolId) {
        requireVersionInRepository(repositoryId, versionId);
        List<SymbolRefEndpointDto> rows = jdbcTemplate.query("""
                SELECT s.id AS f_id,
                       s.symbol_key AS f_key,
                       s.qualified_name AS f_qname,
                       s.simple_name AS f_sname,
                       s.canonical_signature AS f_sig,
                       s.kind AS f_kind,
                       s.file_id AS f_file_id,
                       f.file_path AS f_file_path,
                       s.start_line AS f_start_line,
                       s.end_line AS f_end_line
                FROM symbols s
                JOIN files f ON f.id = s.file_id AND f.repository_version_id = s.repository_version_id
                WHERE s.id = ?
                  AND s.repository_version_id = ?
                """,
                (rs, rowNum) -> mapEndpoint(rs, "f"),
                symbolId, versionId);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Symbol not found: " + symbolId);
        }
        return rows.get(0);
    }

    private static RepositoryFileDto mapFileRow(ResultSet rs) throws SQLException {
        return new RepositoryFileDto(
                rs.getObject("id", UUID.class),
                rs.getObject("repository_version_id", UUID.class),
                rs.getString("file_path"),
                rs.getString("previous_path"),
                rs.getString("language"),
                rs.getString("content_hash"),
                rs.getInt("line_count"),
                rs.getBoolean("is_test"),
                toInstant(rs.getTimestamp("created_at")),
                rs.getLong("symbol_count"),
                rs.getLong("reference_count"));
    }

    private static SymbolSummaryDto mapSymbolSummary(ResultSet rs) throws SQLException {
        return new SymbolSummaryDto(
                rs.getObject("id", UUID.class),
                rs.getObject("repository_version_id", UUID.class),
                rs.getObject("file_id", UUID.class),
                rs.getString("file_path"),
                rs.getObject("parent_symbol_id", UUID.class),
                rs.getString("parent_qualified_name"),
                rs.getString("symbol_key"),
                rs.getString("qualified_name"),
                rs.getString("simple_name"),
                rs.getString("canonical_signature"),
                rs.getString("kind"),
                rs.getString("visibility"),
                toStringList(rs.getArray("modifiers")),
                new SourceSpanDto(
                        rs.getInt("start_line"),
                        rs.getInt("end_line"),
                        (Integer) rs.getObject("start_byte"),
                        (Integer) rs.getObject("end_byte"),
                        null,
                        null),
                rs.getBoolean("is_test"),
                rs.getString("extraction_status"));
    }

    private static SymbolReferenceDto mapSymbolReference(ResultSet rs) throws SQLException {
        UUID sourceSymbolId = rs.getObject("source_symbol_id", UUID.class);
        UUID targetSymbolId = rs.getObject("target_symbol_id", UUID.class);
        SymbolRefEndpointDto sourceSymbol = sourceSymbolId != null
                ? new SymbolRefEndpointDto(
                        sourceSymbolId,
                        rs.getString("ss_key"),
                        rs.getString("ss_qname"),
                        rs.getString("ss_sname"),
                        rs.getString("ss_sig"),
                        rs.getString("ss_kind"),
                        rs.getObject("ss_file_id", UUID.class),
                        rs.getString("ss_file_path"),
                        rs.getInt("ss_start_line"),
                        rs.getInt("ss_end_line"))
                : null;
        SymbolRefEndpointDto targetSymbol = targetSymbolId != null
                ? new SymbolRefEndpointDto(
                        targetSymbolId,
                        rs.getString("ts_key"),
                        rs.getString("ts_qname"),
                        rs.getString("ts_sname"),
                        rs.getString("ts_sig"),
                        rs.getString("ts_kind"),
                        rs.getObject("ts_file_id", UUID.class),
                        rs.getString("ts_file_path"),
                        rs.getInt("ts_start_line"),
                        rs.getInt("ts_end_line"))
                : null;
        return new SymbolReferenceDto(
                rs.getObject("id", UUID.class),
                rs.getObject("repository_version_id", UUID.class),
                rs.getString("direction"),
                rs.getString("reference_key"),
                rs.getString("reference_kind"),
                rs.getString("resolution_status"),
                rs.getString("resolution_method"),
                rs.getString("attribution_status"),
                rs.getString("provenance"),
                rs.getObject("source_file_id", UUID.class),
                rs.getString("source_file_path"),
                sourceSymbol,
                targetSymbol,
                rs.getString("qualifier"),
                rs.getString("candidate_target_name"),
                (Integer) rs.getObject("arity"),
                toStringList(rs.getArray("candidate_target_symbol_keys")),
                rs.getString("external_fqn"),
                rs.getString("diagnostic_code"),
                new SourceSpanDto(
                        rs.getInt("start_line"),
                        rs.getInt("end_line"),
                        (Integer) rs.getObject("start_byte"),
                        (Integer) rs.getObject("end_byte"),
                        (Integer) rs.getObject("start_column"),
                        (Integer) rs.getObject("end_column")),
                toInstant(rs.getTimestamp("created_at")));
    }

    private static SymbolRefEndpointDto mapEndpoint(ResultSet rs, String prefix) throws SQLException {
        return new SymbolRefEndpointDto(
                rs.getObject(prefix + "_id", UUID.class),
                rs.getString(prefix + "_key"),
                rs.getString(prefix + "_qname"),
                rs.getString(prefix + "_sname"),
                rs.getString(prefix + "_sig"),
                rs.getString(prefix + "_kind"),
                rs.getObject(prefix + "_file_id", UUID.class),
                rs.getString(prefix + "_file_path"),
                rs.getInt(prefix + "_start_line"),
                rs.getInt(prefix + "_end_line"));
    }

    private static List<String> toStringList(Array sqlArray) throws SQLException {
        if (sqlArray == null) {
            return List.of();
        }
        Object raw = sqlArray.getArray();
        if (raw instanceof String[] strings) {
            return List.of(strings);
        }
        if (raw instanceof Object[] objects) {
            List<String> list = new ArrayList<>(objects.length);
            for (Object obj : objects) {
                if (obj != null) {
                    list.add(obj.toString());
                }
            }
            return List.copyOf(list);
        }
        return List.of();
    }

    private static <T> PagedResponse<T> toPagedResponse(List<T> items, int page, int size, long totalItems) {
        int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + size - 1) / size);
        return new PagedResponse<>(items, page, size, totalItems, totalPages);
    }

    private static Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : null;
    }

    private record EdgePair(UUID sourceSymbolId, UUID targetSymbolId) {
    }

    private record RawEdge(
            UUID id,
            String edgeType,
            String provenance,
            double confidence,
            double weight,
            SymbolRefEndpointDto source,
            SymbolRefEndpointDto target) {
    }

    private static final class DirectionSummaryAccumulator {

        private long total = 0L;
        private final Map<String, Long> byStatus = new LinkedHashMap<>();
        private final Map<String, Long> byKind = new LinkedHashMap<>();
        private final Map<String, Long> byMethod = new LinkedHashMap<>();

        private void add(String status, String kind, String method, long count) {
            total += count;
            byStatus.merge(status, count, Long::sum);
            byKind.merge(kind, count, Long::sum);
            byMethod.merge(method, count, Long::sum);
        }

        private DirectionReferenceCounts build() {
            return new DirectionReferenceCounts(total, byStatus, byKind, byMethod);
        }
    }
}
