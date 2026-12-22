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
            boolean recoveredLease,
            String workerId) {

        public ClaimedWorkerJob(
                UUID id,
                UUID repositoryId,
                String jobType,
                String targetSha,
                UUID pullRequestRevisionId,
                int attemptCount,
                int maxAttempts,
                boolean recoveredLease) {
            this(id, repositoryId, jobType, targetSha, pullRequestRevisionId,
                    attemptCount, maxAttempts, recoveredLease, null);
        }

        public WorkerFileInventoryRepository.VersionFencingContext toFencingContext() {
            return new WorkerFileInventoryRepository.VersionFencingContext(id, workerId, attemptCount);
        }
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
                        (status = 'PENDING' AND next_attempt_at <= clock_timestamp())
                        OR (status = 'RUNNING' AND lease_expires_at < clock_timestamp())
                    )
                      AND attempt_count < max_attempts
                    ORDER BY created_at ASC
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE analysis_jobs j
                SET status = 'RUNNING',
                    worker_id = ?,
                    heartbeat_at = clock_timestamp(),
                    lease_expires_at = clock_timestamp() + (? * interval '1 second'),
                    started_at = COALESCE(j.started_at, clock_timestamp()),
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
                        rs.getBoolean("was_running"),
                        workerId),
                workerId,
                leaseSeconds);
        return claimed.stream().findFirst();
    }

    /**
     * Releases a claimed job back to {@code PENDING} without consuming an attempt when another
     * active worker currently holds indexing ownership on the same repository version.
     */
    @Transactional
    public boolean deferConcurrentJob(UUID jobId, String workerId, Duration retryDelay) {
        long delayMillis = Math.max(100L, retryDelay.toMillis());
        return jdbcTemplate.update(
                """
                UPDATE analysis_jobs
                SET status = 'PENDING',
                    worker_id = NULL,
                    lease_expires_at = NULL,
                    attempt_count = GREATEST(0, attempt_count - 1),
                    next_attempt_at = clock_timestamp() + (? * interval '1 millisecond')
                WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                """,
                delayMillis, jobId, workerId) == 1;
    }

    @Transactional
    public boolean renewLease(UUID jobId, String workerId, Duration leaseDuration) {
        long leaseSeconds = Math.max(1L, leaseDuration.toSeconds());
        return jdbcTemplate.update(
                """
                UPDATE analysis_jobs
                SET heartbeat_at = clock_timestamp(),
                    lease_expires_at = clock_timestamp() + (? * interval '1 second')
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

    public record RepositoryIndexContext(
            UUID repositoryId,
            String repositoryFullName,
            String defaultBranch,
            UUID repositoryVersionId,
            String versionCommitSha) {
    }

    public Optional<UUID> findJobRepositoryVersionId(UUID jobId) {
        List<UUID> ids = jdbcTemplate.query(
                "SELECT repository_version_id FROM analysis_jobs WHERE id = ?",
                (rs, rowNum) -> rs.getObject("repository_version_id", UUID.class),
                jobId);
        return ids.isEmpty() ? Optional.empty() : Optional.ofNullable(ids.get(0));
    }

    public Optional<RepositoryIndexContext> loadRepositoryIndexContext(UUID jobId) {
        List<RepositoryIndexContext> rows = jdbcTemplate.query(
                """
                SELECT r.id AS repository_id,
                       r.full_name,
                       r.default_branch,
                       aj.repository_version_id,
                       rv.commit_sha
                FROM analysis_jobs aj
                JOIN repositories r ON r.id = aj.repository_id
                LEFT JOIN repository_versions rv ON rv.id = aj.repository_version_id
                WHERE aj.id = ?
                """,
                (rs, rowNum) -> new RepositoryIndexContext(
                        rs.getObject("repository_id", UUID.class),
                        rs.getString("full_name"),
                        rs.getString("default_branch"),
                        rs.getObject("repository_version_id", UUID.class),
                        rs.getString("commit_sha")),
                jobId);
        return rows.stream().findFirst();
    }

    public record RepositoryGitAuthContext(
            UUID repositoryId,
            boolean isPrivate,
            String repositoryStatus,
            UUID installationInternalId,
            long githubInstallationId,
            String installationStatus) {
    }

    public Optional<RepositoryGitAuthContext> loadRepositoryGitAuthContext(UUID repositoryId) {
        List<RepositoryGitAuthContext> rows = jdbcTemplate.query(
                """
                SELECT r.id AS repository_id,
                       r.is_private,
                       r.status AS repository_status,
                       gi.id AS installation_internal_id,
                       gi.github_installation_id,
                       gi.status AS installation_status
                FROM repositories r
                JOIN github_installations gi ON gi.id = r.installation_id
                WHERE r.id = ?
                """,
                (rs, rowNum) -> new RepositoryGitAuthContext(
                        rs.getObject("repository_id", UUID.class),
                        rs.getBoolean("is_private"),
                        rs.getString("repository_status"),
                        rs.getObject("installation_internal_id", UUID.class),
                        rs.getLong("github_installation_id"),
                        rs.getString("installation_status")),
                repositoryId);
        return rows.stream().findFirst();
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
