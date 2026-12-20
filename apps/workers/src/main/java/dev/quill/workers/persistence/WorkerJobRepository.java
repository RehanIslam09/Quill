package dev.quill.workers.persistence;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Worker-side JDBC persistence for atomic job claiming, lease renewal, retry backoff,
 * and unenqueued job sweeping.
 */
@Repository
public class WorkerJobRepository {

    public record ClaimedWorkerJob(
            UUID id,
            UUID repositoryId,
            String jobType,
            String targetSha,
            UUID pullRequestRevisionId,
            int attemptCount,
            int maxAttempts,
            boolean recoveredLease) {
    }

    private final JdbcTemplate jdbcTemplate;

    public WorkerJobRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional
    public Optional<ClaimedWorkerJob> claimNextJob(String workerId, Duration leaseDuration) {
        long leaseSeconds = Math.max(1L, leaseDuration.toSeconds());
        String sql = """
                WITH candidate AS (
                    SELECT id, (status = 'RUNNING') AS was_running
                    FROM analysis_jobs
                    WHERE (
                        (status = 'PENDING' AND next_attempt_at <= now())
                        OR (status = 'RUNNING' AND lease_expires_at < now())
                    )
                      AND attempt_count < max_attempts
                    ORDER BY created_at ASC
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE analysis_jobs j
                SET status = 'RUNNING',
                    worker_id = ?,
                    heartbeat_at = now(),
                    lease_expires_at = now() + (? * interval '1 second'),
                    started_at = COALESCE(j.started_at, now()),
                    attempt_count = j.attempt_count + 1
                FROM candidate
                WHERE j.id = candidate.id
                RETURNING j.id, j.repository_id, j.job_type, j.target_sha,
                          j.pull_request_revision_id, j.attempt_count, j.max_attempts,
                          candidate.was_running
                """;
        List<ClaimedWorkerJob> claimed = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new ClaimedWorkerJob(
                        rs.getObject("id", UUID.class),
                        rs.getObject("repository_id", UUID.class),
                        rs.getString("job_type"),
                        rs.getString("target_sha"),
                        rs.getObject("pull_request_revision_id", UUID.class),
                        rs.getInt("attempt_count"),
                        rs.getInt("max_attempts"),
                        rs.getBoolean("was_running")),
                workerId,
                leaseSeconds);
        return claimed.stream().findFirst();
    }

    @Transactional
    public boolean renewLease(UUID jobId, String workerId, Duration leaseDuration) {
        long leaseSeconds = Math.max(1L, leaseDuration.toSeconds());
        return jdbcTemplate.update(
                """
                UPDATE analysis_jobs
                SET heartbeat_at = now(),
                    lease_expires_at = now() + (? * interval '1 second')
                WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                """,
                leaseSeconds, jobId, workerId) == 1;
    }

    @Transactional
    public boolean markCompleted(UUID jobId, String workerId) {
        return jdbcTemplate.update(
                """
                UPDATE analysis_jobs
                SET status = 'COMPLETED',
                    completed_at = now(),
                    lease_expires_at = NULL
                WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                """,
                jobId, workerId) == 1;
    }

    /**
     * Records a job execution failure and returns true if the failure is terminal (exhausted max_attempts).
     */
    @Transactional
    public boolean recordFailure(UUID jobId, String workerId, String errorMessage, Duration retryDelay) {
        long delaySeconds = Math.max(0L, retryDelay.toSeconds());
        List<String> newStatus = jdbcTemplate.query(
                """
                UPDATE analysis_jobs
                SET status = CASE WHEN attempt_count >= max_attempts THEN 'FAILED' ELSE 'PENDING' END,
                    error_message = ?,
                    worker_id = CASE WHEN attempt_count >= max_attempts THEN worker_id ELSE NULL END,
                    lease_expires_at = NULL,
                    next_attempt_at = CASE
                        WHEN attempt_count >= max_attempts THEN next_attempt_at
                        ELSE now() + (? * interval '1 second')
                    END,
                    completed_at = CASE WHEN attempt_count >= max_attempts THEN now() ELSE NULL END
                WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                RETURNING status
                """,
                (rs, rowNum) -> rs.getString("status"),
                errorMessage, delaySeconds, jobId, workerId);
        return !newStatus.isEmpty() && "FAILED".equals(newStatus.get(0));
    }

    @Transactional
    public void markEnqueued(UUID jobId) {
        jdbcTemplate.update("UPDATE analysis_jobs SET enqueued_at = now() WHERE id = ?", jobId);
    }

    public List<UUID> findUnenqueuedPendingJobIds(Duration minAge, int limit) {
        Instant cutoff = Instant.now().minus(minAge);
        return jdbcTemplate.query(
                """
                SELECT id
                FROM analysis_jobs
                WHERE status = 'PENDING'
                  AND enqueued_at IS NULL
                  AND created_at < ?
                ORDER BY created_at ASC
                LIMIT ?
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                Timestamp.from(cutoff),
                limit);
    }

    public record PrIngestionContext(
            UUID repositoryId,
            String repositoryFullName,
            UUID pullRequestId,
            UUID revisionId,
            String baseSha,
            String headSha) {
    }

    public Optional<PrIngestionContext> loadPrIngestionContext(UUID pullRequestRevisionId) {
        List<PrIngestionContext> results = jdbcTemplate.query(
                """
                SELECT r.id AS repository_id,
                       r.full_name,
                       pr.id AS pull_request_id,
                       rev.id AS revision_id,
                       rev.base_sha,
                       rev.head_sha
                FROM pull_request_revisions rev
                JOIN pull_requests pr ON pr.id = rev.pull_request_id
                JOIN repositories r ON r.id = rev.repository_id
                WHERE rev.id = ?
                """,
                (rs, rowNum) -> new PrIngestionContext(
                        rs.getObject("repository_id", UUID.class),
                        rs.getString("full_name"),
                        rs.getObject("pull_request_id", UUID.class),
                        rs.getObject("revision_id", UUID.class),
                        rs.getString("base_sha"),
                        rs.getString("head_sha")),
                pullRequestRevisionId);
        return results.stream().findFirst();
    }

    @Transactional
    public boolean recordPermanentFailure(UUID jobId, String workerId, String errorMessage) {
        return jdbcTemplate.update(
                """
                UPDATE analysis_jobs
                SET status = 'FAILED',
                    error_message = ?,
                    lease_expires_at = NULL,
                    completed_at = now()
                WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                """,
                errorMessage, jobId, workerId) == 1;
    }

    public boolean revisionExists(UUID pullRequestRevisionId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM pull_request_revisions WHERE id = ?",
                Integer.class,
                pullRequestRevisionId);
        return count != null && count == 1;
    }
}
