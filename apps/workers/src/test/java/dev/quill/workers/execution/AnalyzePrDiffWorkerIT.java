package dev.quill.workers.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.diff.DiffLimits;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.diff.PullRequestDiffService;
import dev.quill.workers.ingestion.RemoteUrlResolver;
import dev.quill.workers.ingestion.RepositoryIngestionService;
import dev.quill.workers.persistence.WorkerChangeSetPersistenceRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerJobRepository.PrIngestionContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * End-to-end integration tests for {@code ANALYZE_PR} three-dot PR diff ingestion,
 * bounded resource limits, failure classification, multi-revision isolation, and benchmarks.
 */
@SpringBootTest
@ActiveProfiles("test")
class AnalyzePrDiffWorkerIT extends AbstractWorkersPostgresIntegrationTest {

    @TempDir
    static Path tempGitRoot;

    static Path originRepo;
    static String ancestorSha;
    static String advancedBaseSha;
    static String prHeadOneSha;
    static String prHeadTwoSha;
    static String orphanSha;
    static String largeDiffHeadSha;

    @BeforeAll
    static void initOriginRepo() throws Exception {
        originRepo = tempGitRoot.resolve("pr-diff-origin");
        try (Git git = Git.init().setDirectory(originRepo.toFile()).call()) {
            Path src = originRepo.resolve("src/main/java/com/acme");
            Files.createDirectories(src);
            Files.writeString(src.resolve("Shared.java"), """
                    package com.acme;
                    public class Shared {
                        public String version() { return "v0"; }
                    }
                    """);
            git.add().addFilepattern(".").call();
            ancestorSha = git.commit().setMessage("ancestor").setAuthor("dev", "dev@quill.dev")
                    .call().getId().name();

            // Branch 1: PR branch with two sequential revisions
            git.checkout().setCreateBranch(true).setName("feat-pr").setStartPoint(ancestorSha).call();
            Files.writeString(src.resolve("FeatureOne.java"), """
                    package com.acme;
                    public class FeatureOne {
                        public int compute(int x) {
                            return x + 1;
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            prHeadOneSha = git.commit().setMessage("pr head 1").setAuthor("dev", "dev@quill.dev")
                    .call().getId().name();

            Files.writeString(src.resolve("FeatureOne.java"), """
                    package com.acme;
                    public class FeatureOne {
                        public int compute(int x) {
                            return x + 2;
                        }
                    }
                    """);
            Files.writeString(src.resolve("FeatureTwo.java"), """
                    package com.acme;
                    public class FeatureTwo {}
                    """);
            git.add().addFilepattern(".").call();
            prHeadTwoSha = git.commit().setMessage("pr head 2").setAuthor("dev", "dev@quill.dev")
                    .call().getId().name();

            // Branch 2: Large 120-file commit from ancestor for truncation & benchmark coverage
            git.checkout().setCreateBranch(true).setName("feat-large").setStartPoint(ancestorSha).call();
            Path bulkDir = originRepo.resolve("src/main/java/com/acme/bulk");
            Files.createDirectories(bulkDir);
            for (int i = 0; i < 120; i++) {
                Files.writeString(bulkDir.resolve("Bulk" + i + ".java"),
                        "package com.acme.bulk;\npublic class Bulk" + i + " { int v = " + i + "; }\n");
            }
            git.add().addFilepattern(".").call();
            largeDiffHeadSha = git.commit().setMessage("bulk 120 files").setAuthor("dev", "dev@quill.dev")
                    .call().getId().name();

            // Advance main branch independently with unrelated changes
            git.checkout().setName("master").call();
            Files.writeString(src.resolve("Shared.java"), """
                    package com.acme;
                    public class Shared {
                        public String version() { return "base-only-change"; }
                    }
                    """);
            Files.writeString(src.resolve("MainOnly.java"), "package com.acme; public class MainOnly {}\n");
            git.add().addFilepattern(".").call();
            advancedBaseSha = git.commit().setMessage("advance main").setAuthor("dev", "dev@quill.dev")
                    .call().getId().name();

            // Create orphan commit with zero merge base
            var repo = git.getRepository();
            try (ObjectInserter oi = repo.newObjectInserter()) {
                ObjectId blobId = oi.insert(Constants.OBJ_BLOB, "orphan\n".getBytes(StandardCharsets.UTF_8));
                DirCache dc = DirCache.newInCore();
                DirCacheBuilder builder = dc.builder();
                DirCacheEntry entry = new DirCacheEntry("Orphan.java");
                entry.setFileMode(FileMode.REGULAR_FILE);
                entry.setObjectId(blobId);
                builder.add(entry);
                builder.finish();
                ObjectId treeId = dc.writeTree(oi);
                CommitBuilder cb = new CommitBuilder();
                cb.setTreeId(treeId);
                var ident = new PersonIdent("dev", "dev@quill.dev");
                cb.setAuthor(ident);
                cb.setCommitter(ident);
                cb.setMessage("orphan");
                orphanSha = oi.insert(cb).name();
                oi.flush();
            }
        }
    }

    @TestConfiguration
    static class LocalGitConfig {
        @Bean
        @Primary
        RemoteRepositoryValidator testValidator() {
            return new RemoteRepositoryValidator(true);
        }

        @Bean
        @Primary
        RemoteUrlResolver testRemoteUrlResolver() {
            return fullName -> originRepo.toUri().toString();
        }
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WorkerJobExecutor workerJobExecutor;

    @Autowired
    private WorkerFileInventoryRepository inventoryRepository;

    @Autowired
    private WorkerChangeSetPersistenceRepository changeSetRepository;

    @Autowired
    private AnalyzePrPlaceholderHandler analyzePrHandler;

    @Autowired
    private RepositoryIngestionService ingestionService;

    @Autowired
    private MeterRegistry meterRegistry;

    private UUID repositoryId;
    private UUID pullRequestId;

    @BeforeEach
    void setupRepoAndPr() {
        jdbcTemplate.execute(
                "TRUNCATE TABLE pull_request_file_hunks, pull_request_files, pull_request_change_sets, "
                        + "analysis_jobs, pull_request_revisions, pull_requests, dependency_edges, "
                        + "symbol_references, symbols, files, repository_versions, "
                        + "repositories, github_installations, users CASCADE");

        UUID userId = jdbcTemplate.queryForObject(
                "INSERT INTO users (github_user_id, github_login) VALUES (10, 'dev') RETURNING id", UUID.class);
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, installed_by_user_id, "
                        + "account_login, account_type, status) VALUES (20, ?, 'acme', 'ORGANIZATION', 'ACTIVE') "
                        + "RETURNING id", UUID.class, userId);
        repositoryId = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, 200, 'acme', 'pr-diff-origin', 'acme/pr-diff-origin', 'ACTIVE') RETURNING id",
                UUID.class, instId);
        pullRequestId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, "
                        + "base_branch, head_branch, state) "
                        + "VALUES (?, 7, 'Test PR', 'dev', 'master', 'feat-pr', 'OPEN') RETURNING id",
                UUID.class, repositoryId);
    }

    @Test
    void shouldExecuteEndToEndThreeDotDiffAndPreserveBaseAndHistoryAcrossRevisions() throws Exception {
        // Pre-populate READY base version and verify ANALYZE_PR never creates/mutates base_repository_version_id
        UUID existingBaseVersion = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status) "
                        + "VALUES (?, ?, 'READY') RETURNING id",
                UUID.class, repositoryId, advancedBaseSha);

        UUID rev1 = insertPrRevision(1, advancedBaseSha, prHeadOneSha);
        UUID job1 = insertAnalyzePrJob(rev1, prHeadOneSha, "job-rev1", 3);

        assertTrue(workerJobExecutor.processNextAvailableJob());
        assertEquals("COMPLETED", jobStatus(job1));

        Map<String, Object> cs1 = jdbcTemplate.queryForMap(
                "SELECT id, merge_base_sha, merge_base_strategy, limits_fingerprint, "
                        + "base_repository_version_id, head_repository_version_id, "
                        + "status, total_files_changed, total_hunks, truncated "
                        + "FROM pull_request_change_sets WHERE pull_request_revision_id = ?", rev1);
        assertEquals(ancestorSha, cs1.get("merge_base_sha"));
        assertEquals("SINGLE_LCA", cs1.get("merge_base_strategy"));
        assertNotNull(cs1.get("limits_fingerprint"));
        assertEquals(existingBaseVersion, cs1.get("base_repository_version_id"));
        assertNotNull(cs1.get("head_repository_version_id"));
        assertEquals("COMPLETED", cs1.get("status"));
        assertEquals(1, ((Number) cs1.get("total_files_changed")).intValue());
        assertFalse((Boolean) cs1.get("truncated"));

        // Verify three-dot correctness: ONLY FeatureOne.java changed, NOT base-only MainOnly.java or Shared.java
        List<String> filesRev1 = jdbcTemplate.queryForList(
                "SELECT file_path FROM pull_request_files WHERE change_set_id = ? ORDER BY file_index",
                String.class, cs1.get("id"));
        assertEquals(List.of("src/main/java/com/acme/FeatureOne.java"), filesRev1);

        // Verify zero-clone fast reuse when repeating ANALYZE_PR for rev1
        UUID job1Repeat = insertAnalyzePrJob(rev1, prHeadOneSha, "job-rev1-repeat", 3);
        double acquireBefore = meterRegistry.counter("quill.workspace.acquire.attempts").count();
        assertTrue(workerJobExecutor.processNextAvailableJob());
        assertEquals(acquireBefore, meterRegistry.counter("quill.workspace.acquire.attempts").count());
        assertEquals("COMPLETED", jobStatus(job1Repeat));

        // Out-of-order / multi-revision PR push preserves rev1 change set cleanly
        UUID rev2 = insertPrRevision(2, advancedBaseSha, prHeadTwoSha);
        UUID job2 = insertAnalyzePrJob(rev2, prHeadTwoSha, "job-rev2", 3);
        assertTrue(workerJobExecutor.processNextAvailableJob());
        assertEquals("COMPLETED", jobStatus(job2));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pull_request_change_sets", Integer.class));
        List<String> filesRev2 = jdbcTemplate.queryForList(
                "SELECT file_path FROM pull_request_files WHERE pull_request_revision_id = ? ORDER BY file_index",
                String.class, rev2);
        assertEquals(List.of(
                "src/main/java/com/acme/FeatureOne.java",
                "src/main/java/com/acme/FeatureTwo.java"), filesRev2);

        // Verify true reverse-order execution: revision 2 processed BEFORE revision 1 on prOoo
        UUID prOooId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, "
                        + "base_branch, head_branch, state) "
                        + "VALUES (?, 9, 'OOO PR', 'dev', 'master', 'feat-pr', 'OPEN') RETURNING id",
                UUID.class, repositoryId);
        UUID revOoo2 = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, 2, ?, ?) RETURNING id",
                UUID.class, prOooId, repositoryId, advancedBaseSha, prHeadTwoSha);
        UUID revOoo1 = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, 1, ?, ?) RETURNING id",
                UUID.class, prOooId, repositoryId, advancedBaseSha, prHeadOneSha);
        UUID jobOoo2 = insertAnalyzePrJob(revOoo2, prHeadTwoSha, "job-ooo-2", 3);
        assertTrue(workerJobExecutor.processNextAvailableJob());
        assertEquals("COMPLETED", jobStatus(jobOoo2));
        UUID jobOoo1 = insertAnalyzePrJob(revOoo1, prHeadOneSha, "job-ooo-1", 3);
        assertTrue(workerJobExecutor.processNextAvailableJob());
        assertEquals("COMPLETED", jobStatus(jobOoo1));
        assertEquals("COMPLETED", jdbcTemplate.queryForObject(
                "SELECT status FROM pull_request_change_sets WHERE pull_request_revision_id = ?",
                String.class, revOoo2));

        // Concurrent ANALYZE_PR jobs on exact same revision via WorkerJobExecutor serialize cleanly
        UUID prConcId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, "
                        + "base_branch, head_branch, state) "
                        + "VALUES (?, 10, 'Concurrent PR', 'dev', 'master', 'feat-pr', 'OPEN') RETURNING id",
                UUID.class, repositoryId);
        UUID revConc = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, 1, ?, ?) RETURNING id",
                UUID.class, prConcId, repositoryId, advancedBaseSha, prHeadOneSha);
        UUID concJob1 = insertAnalyzePrJob(revConc, prHeadOneSha, "job-conc-1", 3);
        UUID concJob2 = insertAnalyzePrJob(revConc, prHeadOneSha, "job-conc-2", 3);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> f1 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return workerJobExecutor.processNextAvailableJob();
            });
            Future<Boolean> f2 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return workerJobExecutor.processNextAvailableJob();
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            assertTrue(f1.get(30, TimeUnit.SECONDS));
            assertTrue(f2.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals("COMPLETED", jobStatus(concJob1));
        assertEquals("COMPLETED", jobStatus(concJob2));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pull_request_change_sets WHERE pull_request_revision_id = ?",
                Integer.class, revConc));

        // Bounded Micrometer diff metrics recorded without unbounded repo/path/sha tags
        var timer = meterRegistry.find("quill.diff.duration").timer();
        assertNotNull(timer);
        assertTrue(timer.count() >= 2);
        for (var tag : timer.getId().getTags()) {
            assertFalse(tag.getValue().contains("acme"));
            assertFalse(tag.getValue().contains(prHeadOneSha));
        }
    }

    @Test
    void shouldFailPermanentlyOnNoMergeBaseAndSupportPartialTruncationAndCancellation() {
        // 1. Orphan commit with NO merge base -> permanent failure immediately without exhausting retries
        UUID orphanRev = insertPrRevision(3, advancedBaseSha, orphanSha);
        UUID orphanJob = insertAnalyzePrJob(orphanRev, orphanSha, "job-orphan", 3);
        assertTrue(workerJobExecutor.processNextAvailableJob());
        assertEquals("FAILED", jobStatus(orphanJob));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT attempt_count FROM analysis_jobs WHERE id = ?", Integer.class, orphanJob));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pull_request_change_sets WHERE pull_request_revision_id = ?",
                Integer.class, orphanRev));

        // 2. Truncated large PR marks change set PARTIAL (never COMPLETED) via DiffLimits
        DiffLimits tightLimits = new DiffLimits(
                25, 5_000_000L, 1_048_576, 65_536, 50, 500, 100, 3, Duration.ofSeconds(10), 10);
        PullRequestDiffService tightDiffService = new PullRequestDiffService(
                inventoryRepository, changeSetRepository, tightLimits, meterRegistry);
        UUID largeRev = insertPrRevision(4, ancestorSha, largeDiffHeadSha);
        UUID largeJob = jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, job_type, "
                        + "target_sha, idempotency_key, status, worker_id, attempt_count, lease_expires_at) "
                        + "VALUES (?, ?, 'ANALYZE_PR', ?, 'job-large', 'RUNNING', 'w-1', 1, "
                        + "now() + interval '60 seconds') RETURNING id",
                UUID.class, repositoryId, largeRev, largeDiffHeadSha);
        ClaimedWorkerJob claimedLarge = new ClaimedWorkerJob(
                largeJob, repositoryId, "ANALYZE_PR", largeDiffHeadSha, largeRev, 1, 3, false, "w-1");
        BatchCancellationToken cancelledToken = new BatchCancellationToken();
        cancelledToken.cancel();
        assertThrows(JobOwnershipLostException.class, () ->
                analyzePrHandler.execute(claimedLarge, cancelledToken));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pull_request_change_sets WHERE pull_request_revision_id = ?",
                Integer.class, largeRev));
        jdbcTemplate.update("UPDATE analysis_jobs SET status = 'CANCELLED' WHERE id = ?", largeJob);

        // Benchmark representative ~120-file PR through live worker pipeline & verify PARTIAL/COMPLETED metrics
        UUID benchJob = insertAnalyzePrJob(largeRev, largeDiffHeadSha, "job-bench-120", 3);
        long startNs = System.nanoTime();
        assertTrue(workerJobExecutor.processNextAvailableJob());
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNs).toMillis();
        assertEquals("COMPLETED", jobStatus(benchJob));
        assertTrue(elapsedMs < 60_000L, "120-file PR diff + index took too long: " + elapsedMs + "ms");

        Map<String, Object> fullLargeCs = jdbcTemplate.queryForMap(
                "SELECT id, status, total_files_changed FROM pull_request_change_sets "
                        + "WHERE pull_request_revision_id = ?", largeRev);
        assertEquals("COMPLETED", fullLargeCs.get("status"));
        assertEquals(120, ((Number) fullLargeCs.get("total_files_changed")).intValue());

        // Verify PARTIAL truncation explicitly using tightDiffService on separate PR for same commits
        UUID pr2Id = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, "
                        + "base_branch, head_branch, state) "
                        + "VALUES (?, 8, 'Trunc PR', 'dev', 'master', 'feat-large', 'OPEN') RETURNING id",
                UUID.class, repositoryId);
        UUID truncRev = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, 1, ?, ?) RETURNING id",
                UUID.class, pr2Id, repositoryId, ancestorSha, largeDiffHeadSha);
        UUID truncJobId = jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, job_type, "
                        + "target_sha, idempotency_key, status, worker_id, attempt_count, lease_expires_at) "
                        + "VALUES (?, ?, 'ANALYZE_PR', ?, 'job-trunc', 'RUNNING', 'w-1', 1, "
                        + "now() + interval '60 seconds') RETURNING id",
                UUID.class, repositoryId, truncRev, largeDiffHeadSha);
        ClaimedWorkerJob claimedTrunc = new ClaimedWorkerJob(
                truncJobId, repositoryId, "ANALYZE_PR", largeDiffHeadSha, truncRev, 1, 3, false, "w-1");
        PrIngestionContext ctxTrunc = new PrIngestionContext(
                repositoryId, "acme/pr-diff-origin", pr2Id, truncRev, ancestorSha, largeDiffHeadSha);
        try (var realLease = ingestionService.acquireForPullRequestContext(ctxTrunc)) {
            var res = tightDiffService.computeAndPersist(
                    claimedTrunc, ctxTrunc, realLease, new BatchCancellationToken());
            assertEquals("PARTIAL", res.status());
            assertTrue(res.truncated());
            assertEquals("MAX_FILES_EXCEEDED", res.truncationReason());
            assertEquals(25, res.filesChangedCount());
            assertNotEquals("COMPLETED", res.status());
        }
    }

    private UUID insertPrRevision(int num, String baseSha, String headSha) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, ?, ?, ?) RETURNING id",
                UUID.class, pullRequestId, repositoryId, num, baseSha, headSha);
    }

    private UUID insertAnalyzePrJob(UUID revisionId, String targetSha, String idempotencyKey, int maxAttempts) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, job_type, "
                        + "target_sha, idempotency_key, status, max_attempts) "
                        + "VALUES (?, ?, 'ANALYZE_PR', ?, ?, 'PENDING', ?) RETURNING id",
                UUID.class, repositoryId, revisionId, targetSha, idempotencyKey, maxAttempts);
    }

    private String jobStatus(UUID jobId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM analysis_jobs WHERE id = ?", String.class, jobId);
    }
}
