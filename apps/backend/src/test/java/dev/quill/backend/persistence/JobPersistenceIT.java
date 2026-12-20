package dev.quill.backend.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.backend.AbstractPostgresIntegrationTest;
import dev.quill.backend.persistence.jdbc.AnalysisJobJdbcRepository;
import dev.quill.backend.persistence.jdbc.AnalysisJobJdbcRepository.ClaimedJob;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests for atomic worker job claiming, lease recovery, heartbeats, retry exhaustion,
 * idempotency keys, and unenqueued job sweeping.
 */
@SpringBootTest
@ActiveProfiles("test")
class JobPersistenceIT extends AbstractPostgresIntegrationTest {

    @Autowired
    private AnalysisJobJdbcRepository jobRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanAnalysisJobs() {
        jdbcTemplate.update("DELETE FROM analysis_jobs");
    }

    @Test
    void shouldPreventConcurrentWorkersClaimingSameJob() throws Exception {
        UUID repoId = createTestRepo("job-conc-" + UUID.randomUUID());
        UUID jobId = insertPendingJob(repoId, "idem-conc-" + UUID.randomUUID(), 3);

        var startLatch = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Optional<ClaimedJob>> worker1 = () -> {
                startLatch.await();
                return jobRepository.claimNextJob("worker-1", Duration.ofMinutes(5));
            };
            Callable<Optional<ClaimedJob>> worker2 = () -> {
                startLatch.await();
                return jobRepository.claimNextJob("worker-2", Duration.ofMinutes(5));
            };
            var f1 = pool.submit(worker1);
            var f2 = pool.submit(worker2);
            startLatch.countDown();

            List<ClaimedJob> claimed = new ArrayList<>();
            f1.get().ifPresent(claimed::add);
            f2.get().ifPresent(claimed::add);

            assertEquals(1, claimed.size(), "Exactly one worker should claim the single pending job");
            assertEquals(jobId, claimed.get(0).id());
        }
    }

    @Test
    void shouldRecoverExpiredLeaseAndSupportHeartbeatRenewal() {
        UUID repoId = createTestRepo("job-lease-" + UUID.randomUUID());
        UUID jobId = insertPendingJob(repoId, "idem-lease-" + UUID.randomUUID(), 3);

        ClaimedJob firstClaim = jobRepository.claimNextJob("worker-a", Duration.ofSeconds(30)).orElseThrow();
        assertEquals(1, firstClaim.attemptCount());

        // Heartbeat extends lease while owned by worker-a; wrong worker cannot renew
        assertTrue(jobRepository.renewLease(jobId, "worker-a", Duration.ofMinutes(5)));
        assertFalse(jobRepository.renewLease(jobId, "worker-other", Duration.ofMinutes(5)));

        // Simulate crashed worker-a by expiring lease_expires_at in the past
        jdbcTemplate.update(
                "UPDATE analysis_jobs SET lease_expires_at = now() - interval '10 seconds' WHERE id = ?",
                jobId);

        ClaimedJob recovered = jobRepository.claimNextJob("worker-b", Duration.ofMinutes(5)).orElseThrow();
        assertEquals(jobId, recovered.id());
        assertEquals(2, recovered.attemptCount());
        assertTrue(jobRepository.markCompleted(jobId, "worker-b"));
    }

    @Test
    void shouldExhaustRetriesAndReleaseIdempotencyKeyAfterCompletion() {
        UUID repoId = createTestRepo("job-retry-" + UUID.randomUUID());
        String key = "idem-retry-" + UUID.randomUUID();
        UUID jobId = insertPendingJob(repoId, key, 2);

        // Concurrent active job with same idempotency key is rejected
        assertThrows(DataIntegrityViolationException.class, () -> insertPendingJob(repoId, key, 2));

        // Attempt 1 fails -> returns to PENDING
        jobRepository.claimNextJob("w1", Duration.ofMinutes(5)).orElseThrow();
        assertTrue(jobRepository.recordFailure(jobId, "w1", "transient error", Duration.ZERO));
        assertEquals("PENDING", fetchStatus(jobId));

        // Attempt 2 fails -> attempt_count == max_attempts -> terminal FAILED
        jobRepository.claimNextJob("w2", Duration.ofMinutes(5)).orElseThrow();
        assertTrue(jobRepository.recordFailure(jobId, "w2", "permanent error", Duration.ZERO));
        assertEquals("FAILED", fetchStatus(jobId));

        // Manual re-analysis with same idempotency key is now permitted
        UUID newJobId = insertPendingJob(repoId, key, 2);
        assertEquals("PENDING", fetchStatus(newJobId));
    }

    @Test
    void shouldSweepOnlyUnenqueuedPendingJobs() {
        UUID repoId = createTestRepo("job-sweep-" + UUID.randomUUID());
        UUID unenqueued = insertPendingJob(repoId, "idem-sweep-1-" + UUID.randomUUID(), 2);
        UUID enqueued = insertPendingJob(repoId, "idem-sweep-2-" + UUID.randomUUID(), 2);

        jobRepository.markEnqueued(enqueued);
        jdbcTemplate.update(
                "UPDATE analysis_jobs SET created_at = now() - interval '1 minute' WHERE id IN (?, ?)",
                unenqueued, enqueued);

        List<UUID> swept = jobRepository.findUnenqueuedPendingJobIds(Duration.ofSeconds(15), 10);
        assertTrue(swept.contains(unenqueued));
        assertFalse(swept.contains(enqueued));
    }

    private UUID createTestRepo(String suffix) {
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, ?, 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, Math.abs(suffix.hashCode()) + 500000L, suffix);
        return jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, 'org', ?, ?, 'ACTIVE') RETURNING id",
                UUID.class, instId, Math.abs(suffix.hashCode()) + 600000L, suffix, "org/" + suffix);
    }

    private UUID insertPendingJob(UUID repoId, String key, int maxAttempts) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, job_type, target_sha, idempotency_key, "
                        + "status, max_attempts) VALUES (?, 'INDEX_REPOSITORY', 'sha123', ?, 'PENDING', ?) "
                        + "RETURNING id",
                UUID.class, repoId, key, maxAttempts);
    }

    private String fetchStatus(UUID jobId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM analysis_jobs WHERE id = ?", String.class, jobId);
    }
}
