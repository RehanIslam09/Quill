package dev.quill.backend.persistence.jdbc;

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
 * JDBC persistence operations for durable worker job claiming, lease renewal, retry backoff, and sweeper queries.
 */
@Repository
public class AnalysisJobJdbcRepository {

    public record ClaimedJob(
            UUID id,
            UUID repositoryId,
            String jobType,
            String targetSha,
            UUID pullRequestRevisionId,
            int attemptCount,
            int maxAttempts) {
    }

    private final JdbcTemplate jdbcTemplate;

    public AnalysisJobJdbcRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional
    public Optional<ClaimedJob> claimNextJob(String workerId, Duration leaseDuration) {
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("workerId must not be blank");
        }
        long leaseSeconds = Math.max(1L, leaseDuration.toSeconds());

        String sql = """
                WITH candidate AS (
                    SELECT id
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
                          j.pull_request_revision_id, j.attempt_count, j.max_attempts
                """;

        List<ClaimedJob> claimed = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new ClaimedJob(
                        rs.getObject("id", UUID.class),
                        rs.getObject("repository_id", UUID.class),
                        rs.getString("job_type"),
                        rs.getString("target_sha"),
                        rs.getObject("pull_request_revision_id", UUID.class),
                        rs.getInt("attempt_count"),
                        rs.getInt("max_attempts")),
                workerId,
                leaseSeconds);

        return claimed.stream().findFirst();
    }

    @Transactional
    public boolean renewLease(UUID jobId, String workerId, Duration leaseDuration) {
        long leaseSeconds = Math.max(1L, leaseDuration.toSeconds());
        String sql = """
                UPDATE analysis_jobs
                SET heartbeat_at = now(),
                    lease_expires_at = now() + (? * interval '1 second')
                WHERE id = ?
                  AND worker_id = ?
                  AND status = 'RUNNING'
                """;
        return jdbcTemplate.update(sql, leaseSeconds, jobId, workerId) == 1;
    }

    @Transactional
    public boolean markCompleted(UUID jobId, String workerId) {
        String sql = """
                UPDATE analysis_jobs
                SET status = 'COMPLETED',
                    completed_at = now(),
                    lease_expires_at = NULL
                WHERE id = ?
                  AND worker_id = ?
                  AND status = 'RUNNING'
                """;
        return jdbcTemplate.update(sql, jobId, workerId) == 1;
    }

    @Transactional
    public boolean recordFailure(UUID jobId, String workerId, String errorMessage, Duration retryDelay) {
        long delaySeconds = Math.max(0L, retryDelay.toSeconds());
        String sql = """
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
                WHERE id = ?
                  AND worker_id = ?
                  AND status = 'RUNNING'
                """;
        return jdbcTemplate.update(sql, errorMessage, delaySeconds, jobId, workerId) == 1;
    }

    @Transactional
    public void markEnqueued(UUID jobId) {
        jdbcTemplate.update("UPDATE analysis_jobs SET enqueued_at = now() WHERE id = ?", jobId);
    }

    public List<UUID> findUnenqueuedPendingJobIds(Duration minAge, int limit) {
        Instant cutoff = Instant.now().minus(minAge);
        String sql = """
                SELECT id
                FROM analysis_jobs
                WHERE status = 'PENDING'
                  AND enqueued_at IS NULL
                  AND created_at < ?
                ORDER BY created_at ASC
                LIMIT ?
                """;
        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                Timestamp.from(cutoff),
                limit);
    }
}
