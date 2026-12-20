package dev.quill.workers.persistence;

import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.FileCategory;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Worker-side batch JDBC persistence for repository_versions and files inventory.
 * Idempotent on (repository_version_id, file_path) to preserve existing symbols and chunks.
 */
@Repository
public class WorkerFileInventoryRepository {

    private final JdbcTemplate jdbcTemplate;

    public WorkerFileInventoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional
    public UUID resolveOrCreateRepositoryVersion(UUID repositoryId, String commitSha) {
        jdbcTemplate.update(
                """
                INSERT INTO repository_versions (repository_id, commit_sha, index_status)
                VALUES (?, ?, 'INDEXING')
                ON CONFLICT (repository_id, commit_sha) DO NOTHING
                """,
                repositoryId, commitSha);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM repository_versions WHERE repository_id = ? AND commit_sha = ?",
                UUID.class,
                repositoryId, commitSha);
    }

    @Transactional
    public void upsertDiscoveredFiles(UUID repositoryVersionId, List<DiscoveredFile> indexableFiles) {
        if (indexableFiles.isEmpty()) {
            jdbcTemplate.update("DELETE FROM files WHERE repository_version_id = ?", repositoryVersionId);
            return;
        }
        // If a file's content_hash changed for the same repository_version_id, delete the old row first
        // so ON DELETE CASCADE purges stale symbols, dependency_edges, code_chunks, and code_embeddings.
        String deleteChangedSql = """
                DELETE FROM files
                WHERE repository_version_id = ?
                  AND file_path = ?
                  AND content_hash IS DISTINCT FROM ?
                """;
        jdbcTemplate.batchUpdate(deleteChangedSql, indexableFiles, 500, (ps, file) -> {
            ps.setObject(1, repositoryVersionId);
            ps.setString(2, file.relativePath());
            ps.setString(3, file.contentHash());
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
        jdbcTemplate.batchUpdate(sql, indexableFiles, 500, (ps, file) -> {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, repositoryVersionId);
            ps.setString(3, file.relativePath());
            ps.setString(4, file.language().name());
            ps.setString(5, file.contentHash());
            ps.setInt(6, file.lineCount());
            ps.setBoolean(7, file.category() == FileCategory.TEST_CODE);
        });

        String[] currentPaths = indexableFiles.stream().map(DiscoveredFile::relativePath).toArray(String[]::new);
        jdbcTemplate.update(
                con -> {
                    var ps = con.prepareStatement(
                            "DELETE FROM files WHERE repository_version_id = ? AND NOT (file_path = ANY(?))");
                    ps.setObject(1, repositoryVersionId);
                    ps.setArray(2, con.createArrayOf("text", currentPaths));
                    return ps;
                });
    }

    @Transactional
    public void linkJobRepositoryVersion(UUID jobId, UUID repositoryVersionId) {
        jdbcTemplate.update(
                "UPDATE analysis_jobs SET repository_version_id = ? WHERE id = ?",
                repositoryVersionId, jobId);
    }
}
