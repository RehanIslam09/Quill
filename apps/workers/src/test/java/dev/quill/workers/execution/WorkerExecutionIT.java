package dev.quill.workers.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.ExclusionReason;
import dev.quill.engine.indexer.discovery.FileCategory;
import dev.quill.engine.indexer.discovery.FileLanguage;
import dev.quill.engine.indexer.discovery.IndexabilityStatus;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.ingestion.RemoteUrlResolver;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests for worker execution with real local Git repository ingestion,
 * duplicate Redis notification safety, DB sweeper, lease recovery, permanent vs retryable failures,
 * and graceful shutdown.
 */
@SpringBootTest
@ActiveProfiles("test")
class WorkerExecutionIT extends AbstractWorkersPostgresIntegrationTest {

    @TempDir
    static Path tempGitRoot;

    static Path localRemoteRepo;
    static String baseSha;
    static String headSha;

    @BeforeAll
    static void initLocalGitRepo() throws Exception {
        localRemoteRepo = tempGitRoot.resolve("origin-repo");
        try (Git git = Git.init().setDirectory(localRemoteRepo.toFile()).call()) {
            Files.writeString(localRemoteRepo.resolve("Service.java"), "class Service { int x = 1; }");
            git.add().addFilepattern("Service.java").call();
            baseSha = git.commit().setMessage("base").setAuthor("dev", "dev@quill.dev").call().getId().name();

            Files.writeString(localRemoteRepo.resolve("Service.java"), "class Service { int x = 2; }");
            git.add().addFilepattern("Service.java").call();
            headSha = git.commit().setMessage("head").setAuthor("dev", "dev@quill.dev").call().getId().name();
        }
    }

    @TestConfiguration
    static class TestGitConfig {
        @Bean
        @Primary
        RemoteRepositoryValidator testValidator() {
            return new RemoteRepositoryValidator(true);
        }

        @Bean
        @Primary
        RemoteUrlResolver testRemoteUrlResolver() {
            return fullName -> {
                if ("w-org/transient-retry-repo".equals(fullName)) {
                    throw new RepositoryIngestionException(
                            FailureKind.TRANSIENT_NETWORK_ERROR, "Simulated transient clone failure");
                }
                return localRemoteRepo.toUri().toString();
            };
        }
    }

    @Value("${quill.jobs.redis-queue-key}")
    private String redisQueueKey;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private WorkerJobExecutor jobExecutor;

    @Autowired
    private WorkerLifecycleService lifecycleService;

    @Autowired
    private WorkerFileInventoryRepository inventoryRepository;

    private UUID repositoryId;
    private UUID revisionId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM analysis_jobs");
        redisTemplate.delete(redisQueueKey);

        long ghId = System.nanoTime();
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, 'w-org', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, ghId);
        repositoryId = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, 'w-org', ?, ?, 'ACTIVE') RETURNING id",
                UUID.class, instId, ghId + 1, "w-repo-" + ghId, "w-org/w-repo-" + ghId);
        UUID prId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, base_branch, "
                        + "head_branch, state) VALUES (?, 1, 'PR', 'dev', 'main', 'feat', 'OPEN') RETURNING id",
                UUID.class, repositoryId);
        revisionId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, 1, ?, ?) RETURNING id",
                UUID.class, prId, repositoryId, baseSha, headSha);
    }

    @Test
    void shouldExecuteAnalyzePrJobWithGitWorkspaceAndIgnoreDuplicateNotifications() {
        UUID jobId = insertPrJob(revisionId, "idem-exec-" + UUID.randomUUID(), 3);
        redisTemplate.opsForList().leftPush(redisQueueKey, jobId.toString());
        redisTemplate.opsForList().leftPush(redisQueueKey, jobId.toString());

        int processed = jobExecutor.drainAvailableJobs();
        assertEquals(1, processed);
        assertEquals("COMPLETED", fetchStatus(jobId));
        assertEquals(1, fetchAttempts(jobId));

        // Verify Phase 2B file inventory & repository_version persisted and linked
        UUID versionId = jdbcTemplate.queryForObject(
                "SELECT repository_version_id FROM analysis_jobs WHERE id = ?", UUID.class, jobId);
        assertNotNull(versionId);
        Integer fileCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM files WHERE repository_version_id = ? AND file_path = 'Service.java' "
                        + "AND language = 'JAVA'",
                Integer.class, versionId);
        assertEquals(1, fileCount);

        // Verify idempotent re-indexing preserves existing file UUID
        UUID originalFileId = jdbcTemplate.queryForObject(
                "SELECT id FROM files WHERE repository_version_id = ? AND file_path = 'Service.java'",
                UUID.class, versionId);
        UUID secondJobId = insertPrJob(revisionId, "idem-exec-2-" + UUID.randomUUID(), 3);
        assertTrue(jobExecutor.processNextAvailableJob());
        assertEquals("COMPLETED", fetchStatus(secondJobId));
        UUID preservedFileId = jdbcTemplate.queryForObject(
                "SELECT id FROM files WHERE repository_version_id = ? AND file_path = 'Service.java'",
                UUID.class, versionId);
        assertEquals(originalFileId, preservedFileId);

        String existingHash = jdbcTemplate.queryForObject(
                "SELECT content_hash FROM files WHERE id = ?", String.class, originalFileId);

        // Verify stale/deleted files are removed on same-version re-index while kept files retain ID
        jdbcTemplate.update(
                "INSERT INTO files (id, repository_version_id, file_path, language, content_hash, line_count, is_test) "
                        + "VALUES (?, ?, 'Deleted.java', 'JAVA', 'deadbeef', 1, false)",
                UUID.randomUUID(), versionId);
        inventoryRepository.upsertDiscoveredFiles(versionId, List.of(new DiscoveredFile(
                "Service.java", "Service.java", "java", FileLanguage.JAVA, FileCategory.SOURCE_CODE,
                25L, existingHash, 1, false, false, false, false, ExclusionReason.NONE, IndexabilityStatus.INDEXABLE)));
        Integer deletedCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM files WHERE repository_version_id = ? AND file_path = 'Deleted.java'",
                Integer.class, versionId);
        assertEquals(0, deletedCount);
        UUID stillPreservedId = jdbcTemplate.queryForObject(
                "SELECT id FROM files WHERE repository_version_id = ? AND file_path = 'Service.java'",
                UUID.class, versionId);
        assertEquals(originalFileId, stillPreservedId);

        // Verify unchanged content_hash preserves downstream symbols/code_chunks, while
        // changed content_hash cascades deletion of stale symbols and code_chunks.
        UUID symbolId = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, qualified_name, simple_name, "
                        + "kind, resolution_source, start_line, end_line) "
                        + "VALUES (?, ?, 'Service', 'Service', 'CLASS', 'TREE_SITTER', 1, 1) RETURNING id",
                UUID.class, versionId, originalFileId);
        jdbcTemplate.update(
                "INSERT INTO code_chunks (repository_version_id, file_id, symbol_id, chunk_index, "
                        + "content, search_document, content_hash, token_count, start_line, end_line) "
                        + "VALUES (?, ?, ?, 0, 'class Service {}', 'Service', 'chunk-h1', 3, 1, 1)",
                versionId, originalFileId, symbolId);

        // Re-upsert with identical content_hash: file ID, symbol, and chunk remain intact
        inventoryRepository.upsertDiscoveredFiles(versionId, List.of(new DiscoveredFile(
                "Service.java", "Service.java", "java", FileLanguage.JAVA, FileCategory.SOURCE_CODE,
                25L, existingHash, 1, false, false, false, false, ExclusionReason.NONE, IndexabilityStatus.INDEXABLE)));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbols WHERE id = ?", Integer.class, symbolId));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM code_chunks WHERE file_id = ?", Integer.class, originalFileId));

        // Re-upsert with changed content_hash: old file row deleted -> symbols/chunks cascaded -> new file ID created
        inventoryRepository.upsertDiscoveredFiles(versionId, List.of(new DiscoveredFile(
                "Service.java", "Service.java", "java", FileLanguage.JAVA, FileCategory.SOURCE_CODE,
                30L, "def456", 2, false, false, false, false, ExclusionReason.NONE, IndexabilityStatus.INDEXABLE)));
        UUID newFileId = jdbcTemplate.queryForObject(
                "SELECT id FROM files WHERE repository_version_id = ? AND file_path = 'Service.java'",
                UUID.class, versionId);
        assertFalse(originalFileId.equals(newFileId));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbols WHERE repository_version_id = ?", Integer.class, versionId));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM code_chunks WHERE repository_version_id = ?", Integer.class, versionId));
    }

    @Test
    void shouldSweepUnenqueuedJobAndRecoverExpiredLease() {
        UUID jobId = insertPrJob(revisionId, "idem-sweep-" + UUID.randomUUID(), 3);
        jdbcTemplate.update(
                "UPDATE analysis_jobs SET created_at = now() - interval '1 minute' WHERE id = ?",
                jobId);

        int swept = lifecycleService.sweepUnenqueuedJobs();
        assertEquals(1, swept);
        assertNotNull(redisTemplate.opsForList().rightPop(redisQueueKey));

        jdbcTemplate.update(
                "UPDATE analysis_jobs SET status = 'RUNNING', worker_id = 'dead-worker', "
                        + "lease_expires_at = now() - interval '10 seconds', attempt_count = 1 WHERE id = ?",
                jobId);

        assertTrue(jobExecutor.processNextAvailableJob());
        assertEquals("COMPLETED", fetchStatus(jobId));
        assertEquals(2, fetchAttempts(jobId));
    }

    @Test
    void shouldFailPermanentlyOnMissingRevisionWithoutRetrying() {
        UUID prId = jdbcTemplate.queryForObject(
                "SELECT pull_request_id FROM pull_request_revisions WHERE id = ?", UUID.class, revisionId);
        UUID badRevId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, 2, ?, ?) RETURNING id",
                UUID.class, prId, repositoryId, baseSha, "0".repeat(40));

        UUID jobId = insertPrJob(badRevId, "idem-perm-" + UUID.randomUUID(), 3);
        assertTrue(jobExecutor.processNextAvailableJob());
        assertEquals("FAILED", fetchStatus(jobId));
        assertEquals(1, fetchAttempts(jobId));
    }

    @Test
    void shouldExhaustRetriesForRetryableJobFailure() {
        long ghId = System.nanoTime();
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, 'retry-org', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, ghId);
        UUID retryRepoId = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, 'w-org', 'transient-retry-repo', 'w-org/transient-retry-repo', 'ACTIVE') "
                        + "ON CONFLICT (full_name) DO UPDATE SET status = 'ACTIVE' RETURNING id",
                UUID.class, instId, ghId + 1);
        UUID versionId = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status) "
                        + "VALUES (?, ?, 'PENDING') RETURNING id",
                UUID.class, retryRepoId, headSha);
        UUID jobId = jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status, max_attempts) VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, "
                        + "'PENDING', 2) RETURNING id",
                UUID.class, retryRepoId, versionId, headSha, "idem-fail-" + UUID.randomUUID());

        assertTrue(jobExecutor.processNextAvailableJob());
        assertEquals("PENDING", fetchStatus(jobId));
        assertEquals("INDEXING", jdbcTemplate.queryForObject(
                "SELECT index_status FROM repository_versions WHERE id = ?", String.class, versionId));

        jdbcTemplate.update("UPDATE analysis_jobs SET next_attempt_at = now() WHERE id = ?", jobId);
        assertTrue(jobExecutor.processNextAvailableJob());
        assertEquals("FAILED", fetchStatus(jobId));
        assertEquals(2, fetchAttempts(jobId));
        assertEquals("FAILED", jdbcTemplate.queryForObject(
                "SELECT index_status FROM repository_versions WHERE id = ?", String.class, versionId));
    }

    @Test
    void shouldStartAndStopGracefully() {
        var controlledLifecycle = new WorkerLifecycleService(
                redisTemplate,
                new dev.quill.workers.persistence.WorkerJobRepository(jdbcTemplate),
                jobExecutor,
                redisQueueKey,
                200L,
                500L,
                true);

        controlledLifecycle.start();
        assertTrue(controlledLifecycle.isRunning());
        controlledLifecycle.stop();
        assertFalse(controlledLifecycle.isRunning());
    }

    private UUID insertPrJob(UUID revId, String key, int maxAttempts) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, job_type, target_sha, "
                        + "idempotency_key, status, max_attempts) "
                        + "VALUES (?, ?, 'ANALYZE_PR', ?, ?, 'PENDING', ?) RETURNING id",
                UUID.class, repositoryId, revId, headSha, key, maxAttempts);
    }

    private String fetchStatus(UUID jobId) {
        return jdbcTemplate.queryForObject("SELECT status FROM analysis_jobs WHERE id = ?", String.class, jobId);
    }

    private int fetchAttempts(UUID jobId) {
        return jdbcTemplate.queryForObject(
                "SELECT attempt_count FROM analysis_jobs WHERE id = ?", Integer.class, jobId);
    }
}
