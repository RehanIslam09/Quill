package dev.quill.workers.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.diff.DiffFileChange;
import dev.quill.engine.indexer.diff.DiffFileChangeType;
import dev.quill.engine.indexer.diff.DiffHunk;
import dev.quill.engine.indexer.diff.DiffLimits;
import dev.quill.engine.indexer.diff.MergeBaseStrategy;
import dev.quill.engine.indexer.diff.ThreeDotDiffResult;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.execution.JobOwnershipLostException;
import dev.quill.workers.persistence.WorkerChangeSetPersistenceRepository.PersistedChangeSetResult;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerJobRepository.PrIngestionContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests for V8/V9 PR change-set identity, historical PARTIAL preservation,
 * idempotency, concurrency fencing, transactional rollback, and composite FK isolation.
 */
@SpringBootTest
@ActiveProfiles("test")
class WorkerChangeSetPersistenceIT extends AbstractWorkersPostgresIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WorkerChangeSetPersistenceRepository changeSetRepository;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute(
                "TRUNCATE TABLE pull_request_file_hunks, pull_request_files, pull_request_change_sets, "
                        + "analysis_jobs, pull_request_revisions, pull_requests, repository_versions, "
                        + "repositories, github_installations, users CASCADE");
    }

    @Test
    void shouldComputeDeterministicCanonicalIdentityVectorsAcrossAllDimensions() throws Exception {
        UUID repo1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID repo2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID pr1 = UUID.fromString("33333333-3333-3333-3333-333333333333");
        UUID rev1 = UUID.fromString("44444444-4444-4444-4444-444444444444");
        String base1 = "a".repeat(40);
        String head1 = "b".repeat(40);
        String mb1 = "c".repeat(40);
        String fp1 = DiffLimits.defaults().limitsFingerprint();

        String expectedPreimage = "quill-diff-v2:" + repo1 + ":" + pr1 + ":" + rev1 + ":"
                + base1 + ":" + head1 + ":" + mb1 + ":SINGLE_LCA:jgit-histogram-v1:" + fp1;
        String expectedHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(expectedPreimage.getBytes(StandardCharsets.UTF_8)));

        String k1 = WorkerChangeSetPersistenceRepository.computeChangeSetKey(
                repo1, pr1, rev1, base1, head1, mb1, MergeBaseStrategy.SINGLE_LCA, "jgit-histogram-v1", fp1);
        assertEquals(expectedHash, k1);

        // Distinct along every identity dimension
        assertNotEquals(k1, WorkerChangeSetPersistenceRepository.computeChangeSetKey(
                repo2, pr1, rev1, base1, head1, mb1, MergeBaseStrategy.SINGLE_LCA, "jgit-histogram-v1", fp1));
        assertNotEquals(k1, WorkerChangeSetPersistenceRepository.computeChangeSetKey(
                repo1, pr1, rev1, "d".repeat(40), head1, mb1,
                MergeBaseStrategy.SINGLE_LCA, "jgit-histogram-v1", fp1));
        assertNotEquals(k1, WorkerChangeSetPersistenceRepository.computeChangeSetKey(
                repo1, pr1, rev1, base1, head1, mb1,
                MergeBaseStrategy.RECURSIVE_VIRTUAL_BASE, "jgit-histogram-v1", fp1));
        assertNotEquals(k1, WorkerChangeSetPersistenceRepository.computeChangeSetKey(
                repo1, pr1, rev1, base1, head1, mb1,
                MergeBaseStrategy.SINGLE_LCA, "jgit-histogram-v2", fp1));
        assertNotEquals(k1, WorkerChangeSetPersistenceRepository.computeChangeSetKey(
                repo1, pr1, rev1, base1, head1, mb1,
                MergeBaseStrategy.SINGLE_LCA, "jgit-histogram-v1", "other-fp"));
    }

    @Test
    void shouldPersistIdempotentlyAndPreserveHistoricalRevisionsAndSeparateBaseOrMergeBase() {
        SeedFixture f = seedRepoPrRevisionAndRunningJob("1".repeat(40), "2".repeat(40), "worker-1", 1);
        DiffLimits limits = testLimits(100);
        ThreeDotDiffResult diff1 = sampleDiff("1".repeat(40), "2".repeat(40), "0".repeat(40), false, null);

        PersistedChangeSetResult first = changeSetRepository.persistChangeSet(
                f.context(), f.baseVerId(), f.headVerId(), diff1, limits, f.fencing(), () -> false);
        assertFalse(first.reused());
        assertEquals("COMPLETED", first.status());
        assertEquals(2, first.filesChangedCount());
        assertEquals(2, first.totalHunks());

        // 1. Repeated ingestion for identical revision & merge base reuses immutable COMPLETED row
        PersistedChangeSetResult second = changeSetRepository.persistChangeSet(
                f.context(), f.baseVerId(), f.headVerId(), diff1, limits, f.fencing(), () -> false);
        assertTrue(second.reused());
        assertEquals(first.changeSetId(), second.changeSetId());
        assertEquals(1, count("pull_request_change_sets"));
        assertEquals(2, count("pull_request_files"));
        assertEquals(2, count("pull_request_file_hunks"));

        // 2. Same head SHA with different base SHA (new revision) -> distinct change set
        UUID rev2 = insertPrRevision(f.prId(), f.repoId(), 2, "3".repeat(40), "2".repeat(40));
        UUID job2 = insertRunningJob(f.repoId(), rev2, f.headVerId(), "2".repeat(40), "worker-1", 1);
        PrIngestionContext ctx2 = new PrIngestionContext(
                f.repoId(), "acme/app", f.prId(), rev2, "3".repeat(40), "2".repeat(40));
        ThreeDotDiffResult diff2 = sampleDiff("3".repeat(40), "2".repeat(40), "4".repeat(40), false, null);

        PersistedChangeSetResult sameHeadDiffBase = changeSetRepository.persistChangeSet(
                ctx2, null, f.headVerId(), diff2, limits,
                new VersionFencingContext(job2, "worker-1", 1), () -> false);
        assertFalse(sameHeadDiffBase.reused());
        assertNotEquals(first.changeSetId(), sameHeadDiffBase.changeSetId());

        // 3. New head SHA (revision 3) -> distinct change set, historical rows preserved
        UUID ver3 = insertVersion(f.repoId(), "5".repeat(40));
        UUID rev3 = insertPrRevision(f.prId(), f.repoId(), 3, "1".repeat(40), "5".repeat(40));
        UUID job3 = insertRunningJob(f.repoId(), rev3, ver3, "5".repeat(40), "worker-1", 1);
        PrIngestionContext ctx3 = new PrIngestionContext(
                f.repoId(), "acme/app", f.prId(), rev3, "1".repeat(40), "5".repeat(40));
        ThreeDotDiffResult diff3 = sampleDiff("1".repeat(40), "5".repeat(40), "0".repeat(40), false, null);

        PersistedChangeSetResult newHead = changeSetRepository.persistChangeSet(
                ctx3, f.baseVerId(), ver3, diff3, limits,
                new VersionFencingContext(job3, "worker-1", 1), () -> false);
        assertNotEquals(first.changeSetId(), newHead.changeSetId());

        // 4. Changed merge-base SHA for same revision -> distinct row preserved
        ThreeDotDiffResult diffAltMergeBase = sampleDiff("1".repeat(40), "2".repeat(40), "6".repeat(40), false, null);
        PersistedChangeSetResult altMergeBase = changeSetRepository.persistChangeSet(
                f.context(), f.baseVerId(), f.headVerId(), diffAltMergeBase, limits, f.fencing(), () -> false);
        assertNotEquals(first.changeSetId(), altMergeBase.changeSetId());

        assertEquals(4, count("pull_request_change_sets"));
    }

    @Test
    void shouldPreserveHistoricalPartialOnRecomputeReplaceFailedAndRollbackOnCancellation() throws Exception {
        SeedFixture f = seedRepoPrRevisionAndRunningJob("1".repeat(40), "2".repeat(40), "worker-1", 1);
        DiffLimits tightLimits = testLimits(25);
        DiffLimits expandedLimits = testLimits(500);

        // Seed incomplete FAILED attempt matching tightLimits -> replaced cleanly on recovery
        UUID failedId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO pull_request_change_sets (
                    id, repository_id, pull_request_id, pull_request_revision_id,
                    analysis_job_id, change_set_key, base_sha, head_sha, merge_base_sha,
                    merge_base_count, merge_base_strategy, algorithm_version,
                    limits_fingerprint, status, error_message
                ) VALUES (?, ?, ?, ?, ?, 'seed-failed-key', '1', '2', ?, 1, 'SINGLE_LCA', ?, ?, 'FAILED', 'boom')
                """,
                failedId, f.repoId(), f.prId(), f.revId(), f.jobId(), "0".repeat(40),
                ThreeDotDiffResult.ALGORITHM_VERSION, tightLimits.limitsFingerprint());

        // Cancellation mid-batch rolls back completely without deleting FAILED seed or leaving orphan files/hunks
        ThreeDotDiffResult partialDiff = sampleDiff(
                "1".repeat(40), "2".repeat(40), "0".repeat(40), true, "MAX_FILES_EXCEEDED");
        AtomicInteger checks = new AtomicInteger(0);
        assertThrows(JobOwnershipLostException.class, () ->
                changeSetRepository.persistChangeSet(
                        f.context(), f.baseVerId(), f.headVerId(), partialDiff, tightLimits,
                        f.fencing(), () -> checks.incrementAndGet() >= 2));
        assertEquals(1, count("pull_request_change_sets"));
        assertEquals(0, count("pull_request_files"));
        assertEquals(0, count("pull_request_file_hunks"));

        // Recover FAILED -> PARTIAL under tightLimits
        PersistedChangeSetResult partialRes = changeSetRepository.persistChangeSet(
                f.context(), f.baseVerId(), f.headVerId(), partialDiff, tightLimits, f.fencing(), () -> false);
        assertNotEquals(failedId, partialRes.changeSetId());
        assertEquals("PARTIAL", partialRes.status());
        assertEquals(2, count("pull_request_files"));

        // Same tightLimits: PARTIAL is reused idempotently
        assertTrue(changeSetRepository.hasReusableChangeSet(
                f.revId(), ThreeDotDiffResult.ALGORITHM_VERSION, tightLimits.limitsFingerprint()));
        PersistedChangeSetResult sameLimitsReuse = changeSetRepository.persistChangeSet(
                f.context(), f.baseVerId(), f.headVerId(), partialDiff, tightLimits, f.fencing(), () -> false);
        assertTrue(sameLimitsReuse.reused());
        assertEquals(partialRes.changeSetId(), sameLimitsReuse.changeSetId());

        // Increased limits (expandedLimits): NOT reusable yet, concurrent recomputation produces ONE COMPLETED row
        // AND preserves the historical PARTIAL row & its files/hunks!
        assertFalse(changeSetRepository.hasReusableChangeSet(
                f.revId(), ThreeDotDiffResult.ALGORITHM_VERSION, expandedLimits.limitsFingerprint()));

        UUID jobB = insertRunningJob(f.repoId(), f.revId(), f.headVerId(), "2".repeat(40), "worker-b", 1);
        ThreeDotDiffResult fullDiff = sampleDiff("1".repeat(40), "2".repeat(40), "0".repeat(40), false, null);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<PersistedChangeSetResult> futA = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return changeSetRepository.persistChangeSet(
                        f.context(), f.baseVerId(), f.headVerId(), fullDiff, expandedLimits,
                        f.fencing(), () -> false);
            });
            Future<PersistedChangeSetResult> futB = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return changeSetRepository.persistChangeSet(
                        f.context(), f.baseVerId(), f.headVerId(), fullDiff, expandedLimits,
                        new VersionFencingContext(jobB, "worker-b", 1), () -> false);
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            PersistedChangeSetResult resA = futA.get(15, TimeUnit.SECONDS);
            PersistedChangeSetResult resB = futB.get(15, TimeUnit.SECONDS);

            // Exactly one created COMPLETED, the other reused it
            assertEquals("COMPLETED", resA.status());
            assertEquals("COMPLETED", resB.status());
            assertEquals(resA.changeSetId(), resB.changeSetId());
            assertTrue(resA.reused() ^ resB.reused());
            UUID completedId = resA.changeSetId();
            UUID linkedSupersedes = resA.reused() ? resB.supersedesChangeSetId() : resA.supersedesChangeSetId();
            assertEquals(partialRes.changeSetId(), linkedSupersedes);

            // Historical PARTIAL record and its files/hunks are PRESERVED!
            assertEquals(2, count("pull_request_change_sets"));
            assertEquals(4, count("pull_request_files"));
            assertEquals(4, count("pull_request_file_hunks"));
            assertEquals(2, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM pull_request_files WHERE change_set_id = ?",
                    Integer.class, partialRes.changeSetId()));

            // COMPLETED row is immutable and now preferred even when querying under tightLimits
            var summaryTight = changeSetRepository.findLatestReusableChangeSet(
                    f.revId(), ThreeDotDiffResult.ALGORITHM_VERSION, tightLimits.limitsFingerprint());
            assertTrue(summaryTight.isPresent());
            assertEquals(completedId, summaryTight.get().changeSetId());
            assertEquals("COMPLETED", summaryTight.get().status());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void shouldRejectStaleWorkerFencingAndCrossRepoForeignKeys() {
        SeedFixture f = seedRepoPrRevisionAndRunningJob("1".repeat(40), "2".repeat(40), "worker-2", 2);
        ThreeDotDiffResult diff = sampleDiff("1".repeat(40), "2".repeat(40), "0".repeat(40), false, null);
        DiffLimits limits = testLimits(500);

        VersionFencingContext staleFencing = new VersionFencingContext(f.jobId(), "worker-1", 1);
        assertThrows(JobOwnershipLostException.class, () ->
                changeSetRepository.persistChangeSet(
                        f.context(), f.baseVerId(), f.headVerId(), diff, limits, staleFencing, () -> false));
        assertEquals(0, count("pull_request_change_sets"));

        UUID otherRepoId = insertRepo(f.instId(), 999L, "acme/other");
        UUID otherVerId = insertVersion(otherRepoId, "a".repeat(40));
        assertThrows(DataIntegrityViolationException.class, () ->
                changeSetRepository.persistChangeSet(
                        f.context(), otherVerId, f.headVerId(), diff, limits, f.fencing(), () -> false));
    }

    private static DiffLimits testLimits(int maxFiles) {
        return new DiffLimits(
                maxFiles, 2_000, 5_242_880L, 1_048_576, 262_144, 200, 500, 1_000, 3, Duration.ofSeconds(30), 1);
    }

    private static ThreeDotDiffResult sampleDiff(
            String baseSha, String headSha, String mergeBaseSha, boolean partial, String reason) {
        DiffHunk h1 = new DiffHunk(0, "hk1-" + mergeBaseSha, 1, 1, 1, 2,
                "@@ -1,1 +1,2 @@", "-int a;\n+int a;\n+int b;", 22, false, false, false, null);
        DiffHunk h2 = new DiffHunk(0, "hk2-" + mergeBaseSha, 0, 0, 1, 1,
                "@@ -0,0 +1,1 @@", "+class Added {}", 15, false, false, false, null);
        DiffFileChange f1 = new DiffFileChange(
                0, "src/A.java", null, DiffFileChangeType.MODIFIED, "JAVA",
                "100644", "100644", "a".repeat(40), "b".repeat(40),
                null, false, false, null, 2, 1, 22, false, List.of(h1));
        DiffFileChange f2 = new DiffFileChange(
                1, "src/B.java", null, DiffFileChangeType.ADDED, "JAVA",
                null, "100644", null, "c".repeat(40),
                null, false, false, null, 1, 0, 15, false, List.of(h2));
        return new ThreeDotDiffResult(
                baseSha, headSha, mergeBaseSha, 1, MergeBaseStrategy.SINGLE_LCA,
                ThreeDotDiffResult.ALGORITHM_VERSION, partial, reason, 2, 2, 3, 1, 2, 37L,
                0, 0, 5L, 1L, List.of(f1, f2));
    }

    private int count(String table) {
        Integer c = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return c != null ? c : 0;
    }

    private SeedFixture seedRepoPrRevisionAndRunningJob(
            String baseSha, String headSha, String workerId, int attempt) {
        UUID userId = jdbcTemplate.queryForObject(
                "INSERT INTO users (github_user_id, github_login) VALUES (1, 'dev') RETURNING id", UUID.class);
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, installed_by_user_id, "
                        + "account_login, account_type, status) VALUES (10, ?, 'acme', 'ORGANIZATION', 'ACTIVE') "
                        + "RETURNING id", UUID.class, userId);
        UUID repoId = insertRepo(instId, 100L, "acme/app");
        UUID baseVerId = insertVersion(repoId, baseSha);
        UUID headVerId = insertVersion(repoId, headSha);
        UUID prId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, "
                        + "base_branch, head_branch, state) "
                        + "VALUES (?, 42, 'PR', 'dev', 'main', 'feat', 'OPEN') RETURNING id",
                UUID.class, repoId);
        UUID revId = insertPrRevision(prId, repoId, 1, baseSha, headSha);
        UUID jobId = insertRunningJob(repoId, revId, headVerId, headSha, workerId, attempt);
        PrIngestionContext context = new PrIngestionContext(repoId, "acme/app", prId, revId, baseSha, headSha);
        return new SeedFixture(instId, repoId, baseVerId, headVerId, prId, revId, jobId,
                context, new VersionFencingContext(jobId, workerId, attempt));
    }

    private UUID insertRepo(UUID instId, long ghRepoId, String fullName) {
        String[] parts = fullName.split("/");
        return jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, ?, ?, ?, 'ACTIVE') RETURNING id",
                UUID.class, instId, ghRepoId, parts[0], parts[1], fullName);
    }

    private UUID insertVersion(UUID repoId, String sha) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status) "
                        + "VALUES (?, ?, 'READY') RETURNING id",
                UUID.class, repoId, sha);
    }

    private UUID insertPrRevision(UUID prId, UUID repoId, int num, String base, String head) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, ?, ?, ?) RETURNING id",
                UUID.class, prId, repoId, num, base, head);
    }

    private UUID insertRunningJob(
            UUID repoId, UUID revId, UUID verId, String headSha, String workerId, int attempt) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, repository_version_id, "
                        + "job_type, target_sha, idempotency_key, status, worker_id, attempt_count, "
                        + "lease_expires_at) "
                        + "VALUES (?, ?, ?, 'ANALYZE_PR', ?, ?, 'RUNNING', ?, ?, ?) RETURNING id",
                UUID.class, repoId, revId, verId, headSha, "job-" + UUID.randomUUID(),
                workerId, attempt, Timestamp.from(Instant.now().plusSeconds(60)));
    }

    private record SeedFixture(
            UUID instId,
            UUID repoId,
            UUID baseVerId,
            UUID headVerId,
            UUID prId,
            UUID revId,
            UUID jobId,
            PrIngestionContext context,
            VersionFencingContext fencing) {
    }
}
