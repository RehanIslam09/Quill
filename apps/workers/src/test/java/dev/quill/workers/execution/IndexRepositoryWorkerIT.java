package dev.quill.workers.execution;

import static org.assertj.core.api.Assertions.assertThat;

import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.ingestion.RemoteUrlResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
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
 * End-to-end integration tests for {@code INDEX_REPOSITORY} worker execution against real
 * PostgreSQL 17, Redis, and local Git repositories.
 */
@SpringBootTest
@ActiveProfiles("test")
class IndexRepositoryWorkerIT extends AbstractWorkersPostgresIntegrationTest {

    @TempDir
    static Path tempGitRoot;

    static Path javaRemoteRepo;
    static Path docsRemoteRepo;
    static String alphaSha;
    static String fullJavaSha;
    static String partialSha;
    static String docsOnlySha;

    @BeforeAll
    static void initLocalGitRepos() throws Exception {
        javaRemoteRepo = tempGitRoot.resolve("java-origin-repo");
        try (Git git = Git.init().setDirectory(javaRemoteRepo.toFile()).call()) {
            Files.writeString(javaRemoteRepo.resolve(".gitignore"), "*.log\n");
            Files.writeString(javaRemoteRepo.resolve("README.md"), "# Index Test Repo\n");
            Files.writeString(javaRemoteRepo.resolve("ignored.log"), "secret log line");
            Path pkgDir = javaRemoteRepo.resolve("src/main/java/com/acme");
            Files.createDirectories(pkgDir);
            Files.writeString(pkgDir.resolve("AlphaService.java"), """
                    package com.acme;
                    public class AlphaService {
                        public String ping() {
                            return "pong";
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            alphaSha = git.commit().setMessage("alpha").setAuthor("dev", "dev@quill.dev").call().getId().name();

            Files.writeString(pkgDir.resolve("OrderRepository.java"), """
                    package com.acme;
                    public class OrderRepository {
                        public void save(String orderId) {
                        }
                    }
                    """);
            Files.writeString(pkgDir.resolve("OrderService.java"), """
                    package com.acme;
                    public class OrderService {
                        private final OrderRepository repository;

                        public OrderService(OrderRepository repository) {
                            this.repository = repository;
                        }

                        public void submit(String orderId) {
                            repository.save(orderId);
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            fullJavaSha = git.commit().setMessage("full-java").setAuthor("dev", "dev@quill.dev").call().getId().name();

            Files.writeString(pkgDir.resolve("HealthyHelper.java"), """
                    package com.acme;
                    public class HealthyHelper {
                        public int value() {
                            return 1;
                        }
                    }
                    """);
            StringBuilder largeSource = new StringBuilder();
            largeSource.append("package com.acme;\npublic class LargeGenerated {\n");
            for (int i = 0; i < 2050; i++) {
                largeSource.append("    public void m").append(i).append("() {}\n");
            }
            largeSource.append("}\n");
            Files.writeString(pkgDir.resolve("LargeGenerated.java"), largeSource.toString());
            git.add().addFilepattern(".").call();
            partialSha = git.commit().setMessage("partial").setAuthor("dev", "dev@quill.dev").call().getId().name();
        }

        docsRemoteRepo = tempGitRoot.resolve("docs-origin-repo");
        try (Git git = Git.init().setDirectory(docsRemoteRepo.toFile()).call()) {
            Files.createDirectories(docsRemoteRepo.resolve("docs"));
            Files.writeString(docsRemoteRepo.resolve("docs/GUIDE.md"), "# Documentation Only\n");
            git.add().addFilepattern(".").call();
            docsOnlySha = git.commit().setMessage("docs").setAuthor("dev", "dev@quill.dev").call().getId().name();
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
            return fullName -> "idx-org/docs-repo".equals(fullName)
                    ? docsRemoteRepo.toUri().toString()
                    : javaRemoteRepo.toUri().toString();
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

    @BeforeEach
    void resetJobs() {
        jdbcTemplate.update("DELETE FROM analysis_jobs");
        redisTemplate.delete(redisQueueKey);
    }

    @Test
    void shouldExecuteFullIndexRepositoryJobAndPersistAllLayersAndMarkReady() {
        UUID repoId = createRepository("idx-org", "full-repo-" + System.nanoTime());
        UUID versionId = insertVersion(repoId, fullJavaSha, "PENDING");
        UUID jobId = insertIndexJob(repoId, versionId, fullJavaSha);

        assertThat(jobExecutor.processNextAvailableJob()).isTrue();

        assertThat(fetchJobStatus(jobId)).isEqualTo("COMPLETED");
        assertThat(fetchAttempts(jobId)).isEqualTo(1);
        assertThat(fetchVersionStatus(versionId)).isEqualTo("READY");
        assertThat(fetchIndexedAt(versionId)).isNotNull();

        assertThat(countRows("files", versionId)).isGreaterThanOrEqualTo(4);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM files WHERE repository_version_id = ? AND file_path = 'ignored.log'",
                Integer.class, versionId)).isZero();

        Integer serviceSymbols = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbols WHERE repository_version_id = ? "
                        + "AND qualified_name LIKE '%OrderService%'",
                Integer.class, versionId);
        assertThat(serviceSymbols).isGreaterThanOrEqualTo(2);

        Integer refCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbol_references WHERE repository_version_id = ?",
                Integer.class, versionId);
        assertThat(refCount).isGreaterThan(0);

        Integer edgeCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM dependency_edges WHERE repository_version_id = ?",
                Integer.class, versionId);
        assertThat(edgeCount).isGreaterThan(0);
    }

    @Test
    void shouldCheckoutExactTargetShaRatherThanRemoteBranchHead() {
        UUID repoId = createRepository("idx-org", "alpha-repo-" + System.nanoTime());
        UUID alphaVersionId = insertVersion(repoId, alphaSha, "PENDING");
        UUID jobId = insertIndexJob(repoId, alphaVersionId, alphaSha);

        assertThat(jobExecutor.processNextAvailableJob()).isTrue();

        assertThat(fetchJobStatus(jobId)).isEqualTo("COMPLETED");
        assertThat(fetchVersionStatus(alphaVersionId)).isEqualTo("READY");
        assertThat(fetchIndexedAt(alphaVersionId)).isNotNull();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM files WHERE repository_version_id = ? "
                        + "AND file_path = 'src/main/java/com/acme/AlphaService.java'",
                Integer.class, alphaVersionId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM files WHERE repository_version_id = ? "
                        + "AND file_path = 'src/main/java/com/acme/OrderService.java'",
                Integer.class, alphaVersionId)).isZero();
    }

    @Test
    void shouldMarkPartialWhenAstExtractionEncountersResourceLimitedFile() {
        UUID repoId = createRepository("idx-org", "partial-repo-" + System.nanoTime());
        UUID versionId = insertVersion(repoId, partialSha, "PENDING");
        UUID jobId = insertIndexJob(repoId, versionId, partialSha);

        assertThat(jobExecutor.processNextAvailableJob()).isTrue();

        assertThat(fetchJobStatus(jobId)).isEqualTo("COMPLETED");
        assertThat(fetchVersionStatus(versionId)).isEqualTo("PARTIAL");
        assertThat(fetchIndexedAt(versionId)).isNull();

        Integer healthySymbols = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbols WHERE repository_version_id = ? AND simple_name = 'HealthyHelper'",
                Integer.class, versionId);
        assertThat(healthySymbols).isEqualTo(1);
    }

    @Test
    void shouldMarkReadyForRepositoryWithNoJavaFiles() {
        UUID repoId = createRepository("idx-org", "docs-repo");
        UUID versionId = insertVersion(repoId, docsOnlySha, "PENDING");
        UUID jobId = insertIndexJob(repoId, versionId, docsOnlySha);

        assertThat(jobExecutor.processNextAvailableJob()).isTrue();

        assertThat(fetchJobStatus(jobId)).isEqualTo("COMPLETED");
        assertThat(fetchVersionStatus(versionId)).isEqualTo("READY");
        assertThat(fetchIndexedAt(versionId)).isNotNull();
        assertThat(countRows("files", versionId)).isEqualTo(1);
        assertThat(countRows("symbols", versionId)).isZero();
    }

    @Test
    void shouldFailPermanentlyOnInvalidPayloadsAndMissingCommitSha() {
        UUID repoId = createRepository("idx-org", "bad-repo-" + System.nanoTime());

        // 1. Missing repository_version_id
        UUID missingVersionJob = insertIndexJob(repoId, null, alphaSha);
        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(missingVersionJob)).isEqualTo("FAILED");
        assertThat(fetchAttempts(missingVersionJob)).isEqualTo(1);

        // 2. Invalid target SHA format with linked PENDING version
        UUID badShaVersion = insertVersion(repoId, alphaSha, "PENDING");
        UUID badShaJob = insertIndexJob(repoId, badShaVersion, "not-a-hex-sha");
        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(badShaJob)).isEqualTo("FAILED");
        assertThat(fetchAttempts(badShaJob)).isEqualTo(1);
        assertThat(fetchVersionStatus(badShaVersion)).isEqualTo("FAILED");
        assertThat(fetchIndexedAt(badShaVersion)).isNull();

        // 3. Mismatched target_sha vs repository_versions.commit_sha
        UUID mismatchVersion = insertVersion(repoId, fullJavaSha, "PENDING");
        UUID mismatchJob = insertIndexJob(repoId, mismatchVersion, alphaSha);
        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(mismatchJob)).isEqualTo("FAILED");
        assertThat(fetchAttempts(mismatchJob)).isEqualTo(1);
        assertThat(fetchVersionStatus(mismatchVersion)).isEqualTo("FAILED");

        // 4. Valid 40-char nonexistent commit SHA -> non-retryable REVISION_NOT_FOUND
        String missingSha = "0".repeat(40);
        UUID missingCommitVersion = insertVersion(repoId, missingSha, "PENDING");
        UUID missingCommitJob = insertIndexJob(repoId, missingCommitVersion, missingSha);
        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(missingCommitJob)).isEqualTo("FAILED");
        assertThat(fetchAttempts(missingCommitJob)).isEqualTo(1);
        assertThat(fetchVersionStatus(missingCommitVersion)).isEqualTo("FAILED");
        assertThat(fetchIndexedAt(missingCommitVersion)).isNull();
    }

    @Test
    void shouldBeIdempotentWhenReindexingSameRepositoryVersion() {
        UUID repoId = createRepository("idx-org", "idem-repo-" + System.nanoTime());
        UUID versionId = insertVersion(repoId, fullJavaSha, "PENDING");

        UUID firstJob = insertIndexJob(repoId, versionId, fullJavaSha);
        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(firstJob)).isEqualTo("COMPLETED");
        assertThat(fetchVersionStatus(versionId)).isEqualTo("READY");

        UUID fileIdBefore = jdbcTemplate.queryForObject(
                "SELECT id FROM files WHERE repository_version_id = ? "
                        + "AND file_path = 'src/main/java/com/acme/OrderService.java'",
                UUID.class, versionId);
        int symbolCountBefore = countRows("symbols", versionId);
        int refCountBefore = countRows("symbol_references", versionId);
        int edgeCountBefore = countRows("dependency_edges", versionId);

        UUID secondJob = insertIndexJob(repoId, versionId, fullJavaSha);
        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(secondJob)).isEqualTo("COMPLETED");
        assertThat(fetchVersionStatus(versionId)).isEqualTo("READY");

        UUID fileIdAfter = jdbcTemplate.queryForObject(
                "SELECT id FROM files WHERE repository_version_id = ? "
                        + "AND file_path = 'src/main/java/com/acme/OrderService.java'",
                UUID.class, versionId);
        assertThat(fileIdAfter).isEqualTo(fileIdBefore);
        assertThat(countRows("symbols", versionId)).isEqualTo(symbolCountBefore);
        assertThat(countRows("symbol_references", versionId)).isEqualTo(refCountBefore);
        assertThat(countRows("dependency_edges", versionId)).isEqualTo(edgeCountBefore);
    }

    private UUID createRepository(String owner, String name) {
        long ghId = System.nanoTime();
        String fullName = owner + "/" + name;
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, ?, 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, ghId, owner + "-" + ghId);
        return jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, ?, ?, ?, 'ACTIVE') "
                        + "ON CONFLICT (full_name) DO UPDATE SET status = 'ACTIVE' RETURNING id",
                UUID.class, instId, ghId + 1, owner, name, fullName);
    }

    private UUID insertVersion(UUID repoId, String commitSha, String status) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status) "
                        + "VALUES (?, ?, ?) RETURNING id",
                UUID.class, repoId, commitSha, status);
    }

    private UUID insertIndexJob(UUID repoId, UUID versionId, String targetSha) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status, max_attempts) "
                        + "VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, 'PENDING', 3) RETURNING id",
                UUID.class, repoId, versionId, targetSha, "idx-idem-" + UUID.randomUUID());
    }

    private String fetchJobStatus(UUID jobId) {
        return jdbcTemplate.queryForObject("SELECT status FROM analysis_jobs WHERE id = ?", String.class, jobId);
    }

    private int fetchAttempts(UUID jobId) {
        return jdbcTemplate.queryForObject(
                "SELECT attempt_count FROM analysis_jobs WHERE id = ?", Integer.class, jobId);
    }

    private String fetchVersionStatus(UUID versionId) {
        return jdbcTemplate.queryForObject(
                "SELECT index_status FROM repository_versions WHERE id = ?", String.class, versionId);
    }

    private Timestamp fetchIndexedAt(UUID versionId) {
        return jdbcTemplate.queryForObject(
                "SELECT indexed_at FROM repository_versions WHERE id = ?", Timestamp.class, versionId);
    }

    private int countRows(String tableName, UUID versionId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM " + tableName + " WHERE repository_version_id = ?",
                Integer.class, versionId);
        return count != null ? count : 0;
    }
}
