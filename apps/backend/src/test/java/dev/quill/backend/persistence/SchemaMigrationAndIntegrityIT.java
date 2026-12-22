package dev.quill.backend.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.backend.AbstractPostgresIntegrationTest;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies Flyway V1-V5 migrations, 19-table schema, cross-version/cross-repo composite FKs,
 * and two-stage deletion rules against real PostgreSQL 17.
 */
@SpringBootTest
@ActiveProfiles("test")
class SchemaMigrationAndIntegrityIT extends AbstractPostgresIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void shouldMigrateAllTablesAndRequiredIndexes() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = 'public' AND table_type = 'BASE TABLE'",
                String.class);

        Set<String> expected = Set.of(
                "users", "github_installations", "repositories", "repository_connections",
                "repository_versions", "repository_branches", "files", "symbols", "dependency_edges",
                "code_chunks", "embedding_models", "code_embeddings",
                "webhook_deliveries", "pull_requests", "pull_request_revisions",
                "pull_request_files", "pull_request_change_sets", "pull_request_file_hunks",
                "analysis_jobs", "review_findings", "finding_evidence",
                "symbol_references");

        assertTrue(tables.containsAll(expected), "Missing tables: " + expected);

        Set<String> appliedVersions = Set.copyOf(jdbcTemplate.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success = true AND version IS NOT NULL",
                String.class));
        assertEquals(Set.of("1", "2", "3", "4", "5", "6", "7", "8", "9"), appliedVersions);

        List<String> indexes = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'",
                String.class);
        assertTrue(indexes.contains("idx_code_chunks_search_vector"));
        assertTrue(indexes.contains("idx_code_embeddings_hnsw_1536"));
        assertTrue(indexes.contains("uq_embedding_models_single_active"));
        assertTrue(indexes.contains("uq_analysis_jobs_active_idempotency"));
        assertTrue(indexes.contains("uq_symbols_version_key"));
        assertTrue(indexes.contains("idx_symbols_file_id"));
        assertTrue(indexes.contains("uq_symbol_references_version_key"));
        assertTrue(indexes.contains("idx_symbol_references_version_status"));
        assertTrue(indexes.contains("uq_pr_change_sets_single_completed"));
    }

    @Test
    void shouldRejectCrossVersionAndCrossRepositoryViolations() {
        UUID userId = insertUser(90001L, "alice");
        UUID instId = insertInstallation(80001L, userId, "acme");
        UUID repoA = insertRepo(instId, 70001L, "acme", "repo-a");
        UUID repoB = insertRepo(instId, 70002L, "acme", "repo-b");

        UUID verA1 = insertVersion(repoA, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        UUID verA2 = insertVersion(repoA, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        UUID verB1 = insertVersion(repoB, "cccccccccccccccccccccccccccccccccccccccc");

        UUID fileA1 = insertFile(verA1, "src/A.java");
        UUID fileA2 = insertFile(verA2, "src/A.java");
        UUID symA1 = insertSymbol(verA1, fileA1, "A#m1");
        UUID symA2 = insertSymbol(verA2, fileA2, "A#m2");

        // 1. Cross-version dependency edge rejected
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO dependency_edges (repository_version_id, source_symbol_id, target_symbol_id, "
                        + "edge_type, provenance, confidence) VALUES (?, ?, ?, 'CALLS', 'SCIP', 1.0)",
                verA1, symA1, symA2));

        // 2. Cross-repository branch reference rejected
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO repository_branches (repository_id, branch_name, head_commit_sha, latest_version_id) "
                        + "VALUES (?, 'main', 'cccccccccccccccccccccccccccccccccccccccc', ?)",
                repoA, verB1));

        // 3. Cross-repository analysis_job reference rejected
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status) VALUES (?, ?, 'INDEX_REPOSITORY', 'sha', ?, 'PENDING')",
                repoA, verB1, "key-" + UUID.randomUUID()));

        // 4. Invalid PR latest_revision_id pointing to another PR rejected at commit
        UUID prA = insertPr(repoA, 1);
        UUID prB = insertPr(repoB, 1);
        UUID revB = insertPrRevision(prB, repoB, 1, "base", "head");

        assertThrows(DataIntegrityViolationException.class, () -> transactionTemplate.executeWithoutResult(status ->
                jdbcTemplate.update("UPDATE pull_requests SET latest_revision_id = ? WHERE id = ?", revB, prA)));

        // 5. Invalid review_findings referencing job with different pull_request_revision_id rejected
        UUID revA1 = insertPrRevision(prA, repoA, 1, "base1", "head1");
        UUID revA2 = insertPrRevision(prA, repoA, 2, "base2", "head2");
        UUID jobA1 = insertPrJob(repoA, revA1, verA1);

        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO review_findings (repository_id, pull_request_revision_id, analysis_job_id, "
                        + "analyzed_repository_version_id, source, severity, category, file_path, start_line, "
                        + "end_line, confidence, title, body) "
                        + "VALUES (?, ?, ?, ?, 'DETERMINISTIC', 'HIGH', 'BUG', 'A.java', 1, 2, 0.9, 'T', 'B')",
                repoA, revA2, jobA1, verA1));

        // 6. Invalid embedding dimension mismatch rejected
        UUID chunkA1 = insertChunk(verA1, fileA1, symA1, 0);
        UUID modelId = jdbcTemplate.queryForObject(
                "INSERT INTO embedding_models (provider, model_name, model_version, dimension, status) "
                        + "VALUES ('test', 'm-" + UUID.randomUUID() + "', 'v1', 384, 'BUILDING') RETURNING id",
                UUID.class);

        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO code_embeddings (repository_version_id, chunk_id, embedding_model_id, "
                        + "embedding_dimension, status) VALUES (?, ?, ?, 1536, 'PENDING')",
                verA1, chunkA1, modelId));
    }

    @Test
    void shouldEnforceSharedConnectionsAndTwoStageDeletion() {
        UUID u1 = insertUser(91001L, "user1");
        UUID u2 = insertUser(91002L, "user2");
        UUID instId = insertInstallation(81001L, u1, "org1");
        UUID repoId = insertRepo(instId, 71001L, "org1", "shared-repo");

        jdbcTemplate.update(
                "INSERT INTO repository_connections (user_id, repository_id, role) VALUES (?, ?, 'OWNER')",
                u1, repoId);
        jdbcTemplate.update(
                "INSERT INTO repository_connections (user_id, repository_id, role) VALUES (?, ?, 'MAINTAINER')",
                u2, repoId);

        // Removing u1 connection preserves repository and u2 connection
        jdbcTemplate.update("DELETE FROM repository_connections WHERE user_id = ? AND repository_id = ?", u1, repoId);
        Integer remaining = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM repository_connections WHERE repository_id = ?", Integer.class, repoId);
        assertEquals(1, remaining);

        // Create retained finding referencing version -> direct repository delete must be blocked by RESTRICT
        UUID verId = insertVersion(repoId, "dddddddddddddddddddddddddddddddddddddddd");
        UUID prId = insertPr(repoId, 10);
        UUID revId = insertPrRevision(prId, repoId, 1, "b", "h");
        UUID jobId = insertPrJob(repoId, revId, verId);
        UUID findingId = jdbcTemplate.queryForObject(
                "INSERT INTO review_findings (repository_id, pull_request_revision_id, analysis_job_id, "
                        + "analyzed_repository_version_id, source, severity, category, file_path, start_line, "
                        + "end_line, confidence, title, body) "
                        + "VALUES (?, ?, ?, ?, 'DETERMINISTIC', 'MEDIUM', 'BUG', 'X.java', 1, 2, 0.8, 'T', 'B') "
                        + "RETURNING id",
                UUID.class, repoId, revId, jobId, verId);
        jdbcTemplate.update(
                "INSERT INTO finding_evidence (repository_id, finding_id, evidence_repository_version_id, "
                        + "file_path, start_line, end_line, excerpt, evidence_type) "
                        + "VALUES (?, ?, ?, 'X.java', 1, 2, 'code', 'DIFF_HUNK')",
                repoId, findingId, verId);

        assertThrows(DataIntegrityViolationException.class, () ->
                jdbcTemplate.update("DELETE FROM repositories WHERE id = ?", repoId));

        // Cross-repo change_set head version must fail
        UUID otherRepo = insertRepo(instId, 31L, "acme", "other");
        UUID otherVer = insertVersion(otherRepo, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbcTemplate.update(
                        "INSERT INTO pull_request_change_sets (repository_id, pull_request_id, "
                                + "pull_request_revision_id, analysis_job_id, change_set_key, base_sha, "
                                + "head_sha, merge_base_sha, merge_base_count, algorithm_version, "
                                + "head_repository_version_id, status) "
                                + "VALUES (?, ?, ?, ?, 'bad-cs', 'base', 'head', 'mb', 1, "
                                + "'jgit-histogram-v1', ?, 'COMPLETED')",
                        repoId, prId, revId, jobId, otherVer));

        // Valid change_set, file, and hunk + cascade check on revision purge
        UUID csId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_change_sets (repository_id, pull_request_id, "
                        + "pull_request_revision_id, analysis_job_id, change_set_key, base_sha, "
                        + "head_sha, merge_base_sha, merge_base_count, algorithm_version, "
                        + "head_repository_version_id, status) "
                        + "VALUES (?, ?, ?, ?, 'good-cs', 'base', 'head', 'mb', 1, "
                        + "'jgit-histogram-v1', ?, 'COMPLETED') RETURNING id",
                UUID.class, repoId, prId, revId, jobId, verId);
        UUID prFileId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_files (repository_id, change_set_id, pull_request_revision_id, "
                        + "file_index, file_path, change_type, additions, deletions) "
                        + "VALUES (?, ?, ?, 0, 'X.java', 'MODIFIED', 1, 0) RETURNING id",
                UUID.class, repoId, csId, revId);
        // Cross-repo hunk must fail
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbcTemplate.update(
                        "INSERT INTO pull_request_file_hunks (repository_id, change_set_id, "
                                + "pull_request_file_id, hunk_index, hunk_key, old_start_line, old_line_count, "
                                + "new_start_line, new_line_count, hunk_header, patch_excerpt, patch_bytes) "
                                + "VALUES (?, ?, ?, 0, 'hk', 1, 0, 1, 1, '@@ -1,0 +1,1 @@', '+x', 2)",
                        otherRepo, csId, prFileId));
        jdbcTemplate.update(
                "INSERT INTO pull_request_file_hunks (repository_id, change_set_id, "
                        + "pull_request_file_id, hunk_index, hunk_key, old_start_line, old_line_count, "
                        + "new_start_line, new_line_count, hunk_header, patch_excerpt, patch_bytes) "
                        + "VALUES (?, ?, ?, 0, 'hk', 1, 0, 1, 1, '@@ -1,0 +1,1 @@', '+x', 2)",
                repoId, csId, prFileId);

        // V9: PARTIAL historical preservation with distinct limits_fingerprint + single COMPLETED enforcement
        UUID partialCs = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_change_sets (repository_id, pull_request_id, "
                        + "pull_request_revision_id, analysis_job_id, change_set_key, base_sha, "
                        + "head_sha, merge_base_sha, merge_base_count, merge_base_strategy, "
                        + "algorithm_version, limits_fingerprint, status) "
                        + "VALUES (?, ?, ?, ?, 'partial-cs', 'base', 'head', 'mb', 1, "
                        + "'SINGLE_LCA', 'jgit-histogram-v1', 'limits-1', 'PARTIAL') RETURNING id",
                UUID.class, repoId, prId, revId, jobId);
        // Second COMPLETED row for same (revision, merge_base, algorithm) must fail uq_pr_change_sets_single_completed
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbcTemplate.update(
                        "INSERT INTO pull_request_change_sets (repository_id, pull_request_id, "
                                + "pull_request_revision_id, analysis_job_id, change_set_key, base_sha, "
                                + "head_sha, merge_base_sha, merge_base_count, merge_base_strategy, "
                                + "algorithm_version, limits_fingerprint, supersedes_change_set_id, status) "
                                + "VALUES (?, ?, ?, ?, 'dup-comp', 'base', 'head', 'mb', 1, "
                                + "'SINGLE_LCA', 'jgit-histogram-v1', 'limits-2', ?, 'COMPLETED')",
                        repoId, prId, revId, jobId, partialCs));
        // Cross-revision supersedes_change_set_id must fail fk_pr_change_sets_supersedes
        UUID rev2Id = insertPrRevision(prId, repoId, 2, "base2", "head2");
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbcTemplate.update(
                        "INSERT INTO pull_request_change_sets (repository_id, pull_request_id, "
                                + "pull_request_revision_id, change_set_key, base_sha, "
                                + "head_sha, merge_base_sha, merge_base_count, merge_base_strategy, "
                                + "algorithm_version, limits_fingerprint, supersedes_change_set_id, status) "
                                + "VALUES (?, ?, ?, 'bad-super', 'base2', 'head2', 'mb', 1, "
                                + "'SINGLE_LCA', 'jgit-histogram-v1', 'limits-2', ?, 'PARTIAL')",
                        repoId, prId, rev2Id, partialCs));

        // Stage 1: Mark for deletion, Stage 2: Purge expired findings/revisions then repository
        jdbcTemplate.update(
                "UPDATE repositories SET status = 'PENDING_DELETE', marked_for_deletion_at = now() WHERE id = ?",
                repoId);
        jdbcTemplate.update("DELETE FROM finding_evidence WHERE repository_id = ?", repoId);
        jdbcTemplate.update("DELETE FROM review_findings WHERE repository_id = ?", repoId);
        jdbcTemplate.update("DELETE FROM pull_request_revisions WHERE repository_id = ?", repoId);
        int deleted = jdbcTemplate.update("DELETE FROM repositories WHERE id = ?", repoId);
        assertEquals(1, deleted);
    }

    private UUID insertUser(long ghId, String login) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO users (github_user_id, github_login) VALUES (?, ?) RETURNING id",
                UUID.class, ghId, login);
    }

    private UUID insertInstallation(long ghInstId, UUID byUser, String login) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, installed_by_user_id, "
                        + "account_login, account_type, status) VALUES (?, ?, ?, 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, ghInstId, byUser, login);
    }

    private UUID insertRepo(UUID instId, long ghRepoId, String owner, String name) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, ?, ?, ?, 'ACTIVE') RETURNING id",
                UUID.class, instId, ghRepoId, owner, name, owner + "/" + name);
    }

    private UUID insertVersion(UUID repoId, String sha) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status) "
                        + "VALUES (?, ?, 'READY') RETURNING id",
                UUID.class, repoId, sha);
    }

    private UUID insertFile(UUID verId, String path) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO files (repository_version_id, file_path, language, content_hash, line_count) "
                        + "VALUES (?, ?, 'java', 'hash', 50) RETURNING id",
                UUID.class, verId, path);
    }

    private UUID insertSymbol(UUID verId, UUID fileId, String qname) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, qualified_name, simple_name, kind, "
                        + "resolution_source, start_line, end_line) "
                        + "VALUES (?, ?, ?, 'm', 'METHOD', 'SCIP', 1, 10) RETURNING id",
                UUID.class, verId, fileId, qname);
    }

    private UUID insertChunk(UUID verId, UUID fileId, UUID symId, int idx) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO code_chunks (repository_version_id, file_id, symbol_id, chunk_index, content, "
                        + "search_document, content_hash, token_count, start_line, end_line) "
                        + "VALUES (?, ?, ?, ?, 'void m(){}', 'm', 'chash', 5, 1, 5) RETURNING id",
                UUID.class, verId, fileId, symId, idx);
    }

    private UUID insertPr(UUID repoId, int num) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, base_branch, "
                        + "head_branch, state) VALUES (?, ?, 'PR', 'dev', 'main', 'feat', 'OPEN') RETURNING id",
                UUID.class, repoId, num);
    }

    private UUID insertPrRevision(UUID prId, UUID repoId, int revNum, String base, String head) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, ?, ?, ?) RETURNING id",
                UUID.class, prId, repoId, revNum, base, head);
    }

    private UUID insertPrJob(UUID repoId, UUID revId, UUID verId) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, repository_version_id, "
                        + "job_type, target_sha, idempotency_key, status) "
                        + "VALUES (?, ?, ?, 'ANALYZE_PR', 'head', ?, 'COMPLETED') RETURNING id",
                UUID.class, repoId, revId, verId, "job-" + UUID.randomUUID());
    }
}
