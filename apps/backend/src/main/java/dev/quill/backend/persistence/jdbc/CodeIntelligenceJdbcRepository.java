package dev.quill.backend.persistence.jdbc;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JDBC bulk persistence and graph/FTS query operations for code intelligence tables.
 */
@Repository
public class CodeIntelligenceJdbcRepository {

    public record FileRow(
            UUID id,
            UUID repositoryVersionId,
            String filePath,
            String language,
            String contentHash,
            int lineCount,
            boolean isTest) {
    }

    public record SymbolRow(
            UUID id,
            UUID repositoryVersionId,
            UUID fileId,
            UUID parentSymbolId,
            String scipSymbol,
            String qualifiedName,
            String simpleName,
            String kind,
            String resolutionSource,
            int startLine,
            int endLine,
            boolean isTest) {
    }

    public record DependencyEdgeRow(
            UUID repositoryVersionId,
            UUID sourceSymbolId,
            UUID targetSymbolId,
            String edgeType,
            String provenance,
            float confidence,
            float weight) {
    }

    public record CodeChunkRow(
            UUID id,
            UUID repositoryVersionId,
            UUID fileId,
            UUID symbolId,
            int chunkIndex,
            String content,
            String searchDocument,
            String contentHash,
            int tokenCount,
            int startLine,
            int endLine) {
    }

    private final JdbcTemplate jdbcTemplate;

    public CodeIntelligenceJdbcRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional
    public UUID createRepositoryVersion(UUID repositoryId, String commitSha, String indexStatus) {
        String sql = """
                INSERT INTO repository_versions (repository_id, commit_sha, index_status)
                VALUES (?, ?, ?)
                RETURNING id
                """;
        return jdbcTemplate.queryForObject(sql, UUID.class, repositoryId, commitSha, indexStatus);
    }

    @Transactional
    public UUID resolveOrCreateRepositoryVersion(UUID repositoryId, String commitSha, String indexStatus) {
        jdbcTemplate.update(
                """
                INSERT INTO repository_versions (repository_id, commit_sha, index_status)
                VALUES (?, ?, ?)
                ON CONFLICT (repository_id, commit_sha) DO NOTHING
                """,
                repositoryId, commitSha, indexStatus);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM repository_versions WHERE repository_id = ? AND commit_sha = ?",
                UUID.class,
                repositoryId, commitSha);
    }

    @Transactional
    public void upsertFilesIdempotently(List<FileRow> files) {
        if (files.isEmpty()) {
            return;
        }
        String deleteChangedSql = """
                DELETE FROM files
                WHERE repository_version_id = ?
                  AND file_path = ?
                  AND content_hash IS DISTINCT FROM ?
                """;
        jdbcTemplate.batchUpdate(deleteChangedSql, files, 500, (ps, f) -> {
            ps.setObject(1, f.repositoryVersionId());
            ps.setString(2, f.filePath());
            ps.setString(3, f.contentHash());
        });

        String sql = """
                INSERT INTO files (
                    id, repository_version_id, file_path, language, content_hash, line_count, is_test
                )
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (repository_version_id, file_path) DO UPDATE
                SET language = EXCLUDED.language,
                    content_hash = EXCLUDED.content_hash,
                    line_count = EXCLUDED.line_count,
                    is_test = EXCLUDED.is_test
                WHERE files.content_hash IS DISTINCT FROM EXCLUDED.content_hash
                   OR files.language IS DISTINCT FROM EXCLUDED.language
                   OR files.line_count IS DISTINCT FROM EXCLUDED.line_count
                   OR files.is_test IS DISTINCT FROM EXCLUDED.is_test
                """;
        jdbcTemplate.batchUpdate(sql, files, 500, (ps, f) -> {
            ps.setObject(1, f.id());
            ps.setObject(2, f.repositoryVersionId());
            ps.setString(3, f.filePath());
            ps.setString(4, f.language());
            ps.setString(5, f.contentHash());
            ps.setInt(6, f.lineCount());
            ps.setBoolean(7, f.isTest());
        });
    }

    @Transactional
    public void batchInsertFiles(List<FileRow> files) {
        String sql = """
                INSERT INTO files (
                    id, repository_version_id, file_path, language, content_hash, line_count, is_test
                )
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        jdbcTemplate.batchUpdate(sql, files, 500, (ps, f) -> {
            ps.setObject(1, f.id());
            ps.setObject(2, f.repositoryVersionId());
            ps.setString(3, f.filePath());
            ps.setString(4, f.language());
            ps.setString(5, f.contentHash());
            ps.setInt(6, f.lineCount());
            ps.setBoolean(7, f.isTest());
        });
    }

    @Transactional
    public void batchInsertSymbols(List<SymbolRow> symbols) {
        String sql = """
                INSERT INTO symbols (
                    id, repository_version_id, file_id, parent_symbol_id, scip_symbol,
                    qualified_name, simple_name, kind, resolution_source, start_line, end_line, is_test
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        jdbcTemplate.batchUpdate(sql, symbols, 500, (ps, s) -> {
            ps.setObject(1, s.id());
            ps.setObject(2, s.repositoryVersionId());
            ps.setObject(3, s.fileId());
            ps.setObject(4, s.parentSymbolId());
            ps.setString(5, s.scipSymbol());
            ps.setString(6, s.qualifiedName());
            ps.setString(7, s.simpleName());
            ps.setString(8, s.kind());
            ps.setString(9, s.resolutionSource());
            ps.setInt(10, s.startLine());
            ps.setInt(11, s.endLine());
            ps.setBoolean(12, s.isTest());
        });
    }

    @Transactional
    public void batchInsertEdges(List<DependencyEdgeRow> edges) {
        String sql = """
                INSERT INTO dependency_edges (
                    repository_version_id, source_symbol_id, target_symbol_id,
                    edge_type, provenance, confidence, weight
                )
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        jdbcTemplate.batchUpdate(sql, edges, 500, (ps, e) -> {
            ps.setObject(1, e.repositoryVersionId());
            ps.setObject(2, e.sourceSymbolId());
            ps.setObject(3, e.targetSymbolId());
            ps.setString(4, e.edgeType());
            ps.setString(5, e.provenance());
            ps.setFloat(6, e.confidence());
            ps.setFloat(7, e.weight());
        });
    }

    @Transactional
    public void batchInsertChunks(List<CodeChunkRow> chunks) {
        String sql = """
                INSERT INTO code_chunks (
                    id, repository_version_id, file_id, symbol_id, chunk_index,
                    content, search_document, content_hash, token_count, start_line, end_line
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        jdbcTemplate.batchUpdate(sql, chunks, 500, (ps, c) -> {
            ps.setObject(1, c.id());
            ps.setObject(2, c.repositoryVersionId());
            ps.setObject(3, c.fileId());
            ps.setObject(4, c.symbolId());
            ps.setInt(5, c.chunkIndex());
            ps.setString(6, c.content());
            ps.setString(7, c.searchDocument());
            ps.setString(8, c.contentHash());
            ps.setInt(9, c.tokenCount());
            ps.setInt(10, c.startLine());
            ps.setInt(11, c.endLine());
        });
    }
}
