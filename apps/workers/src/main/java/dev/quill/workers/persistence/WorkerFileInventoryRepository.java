package dev.quill.workers.persistence;

import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.FileCategory;
import dev.quill.workers.execution.JobOwnershipLostException;
import dev.quill.workers.execution.PermanentJobFailureException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Worker-side JDBC persistence for {@code repository_versions} lifecycle and {@code files} inventory.
 * Enforces {@code READY} immutability, row-locked concurrency coordination, explicit retry rules for
 * {@code PARTIAL}/{@code FAILED} states, and stale-worker ownership fencing via {@code analysis_jobs}.
 */
@Repository
public class WorkerFileInventoryRepository {

    public enum VersionAcquisitionOutcome {
        ACQUIRED_FOR_INDEXING,
        REUSED_READY,
        REUSED_PARTIAL,
        CONCURRENT_INDEXING_IN_PROGRESS
    }

    public enum ReindexMode {
        NORMAL_REUSE,
        EXPLICIT_RETRY
    }

    public record VersionFencingContext(UUID jobId, String workerId, int attemptCount) {
    }

    public record VersionAcquisitionResult(
            UUID repositoryVersionId,
            String previousStatus,
            String currentStatus,
            VersionAcquisitionOutcome outcome,
            UUID activeOwnerJobId) {

        public boolean shouldIndex() {
            return outcome == VersionAcquisitionOutcome.ACQUIRED_FOR_INDEXING;
        }
    }

    public record VersionStateSnapshot(UUID id, String indexStatus, Instant indexedAt) {
    }

    private final JdbcTemplate jdbcTemplate;

    public WorkerFileInventoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    /**
     * Resolves an existing {@code repository_versions} row for {@code (repositoryId, commitSha)} or
     * creates one in {@code PENDING} state, acquiring indexing ownership only when safe.
     * Enforces consistent lock order ({@code repository_versions} before {@code analysis_jobs}) and
     * requires valid worker fencing.
     */
    @Transactional
    public VersionAcquisitionResult acquireOrReuseVersionForIndexing(
            UUID repositoryId,
            String commitSha,
            VersionFencingContext fencing,
            ReindexMode mode) {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        Objects.requireNonNull(commitSha, "commitSha must not be null");
        Objects.requireNonNull(mode, "mode must not be null");
        requireValidFencing(fencing);

        jdbcTemplate.update(
                """
                INSERT INTO repository_versions (repository_id, commit_sha, index_status, indexed_at)
                VALUES (?, ?, 'PENDING', NULL)
                ON CONFLICT (repository_id, commit_sha) DO NOTHING
                """,
                repositoryId, commitSha);

        VersionStateSnapshot locked = lockVersionByRepoAndSha(repositoryId, commitSha)
                .orElseThrow(() -> new IllegalStateException(
                        "Failed to load repository version after insert for repositoryId=" + repositoryId));

        assertActiveJobLease(fencing);
        return evaluateAndAcquireLockedVersion(locked, fencing, mode);
    }

    /**
     * Evaluates an existing pre-linked {@code repository_versions} row (typically for {@code INDEX_REPOSITORY})
     * under a {@code FOR UPDATE} lock without ever resetting a {@code READY} version.
     * Enforces consistent lock order ({@code repository_versions} before {@code analysis_jobs}) and
     * requires valid worker fencing.
     */
    @Transactional
    public VersionAcquisitionResult acquireExistingVersionForIndexing(
            UUID repositoryVersionId,
            VersionFencingContext fencing,
            ReindexMode mode) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(mode, "mode must not be null");
        requireValidFencing(fencing);

        VersionStateSnapshot locked = lockVersionById(repositoryVersionId)
                .orElseThrow(() -> new PermanentJobFailureException(
                        "Repository version not found: " + repositoryVersionId));

        assertActiveJobLease(fencing);
        return evaluateAndAcquireLockedVersion(locked, fencing, mode);
    }

    /**
     * Explicit non-worker/testing helper to resolve or acquire a version without worker-lease fencing.
     * Never invoke from production worker execution paths.
     */
    @Transactional
    public VersionAcquisitionResult acquireOrReuseVersionUnfencedForTesting(
            UUID repositoryId,
            String commitSha,
            UUID jobId) {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        Objects.requireNonNull(commitSha, "commitSha must not be null");

        jdbcTemplate.update(
                """
                INSERT INTO repository_versions (repository_id, commit_sha, index_status, indexed_at)
                VALUES (?, ?, 'PENDING', NULL)
                ON CONFLICT (repository_id, commit_sha) DO NOTHING
                """,
                repositoryId, commitSha);

        VersionStateSnapshot locked = lockVersionByRepoAndSha(repositoryId, commitSha)
                .orElseThrow(() -> new IllegalStateException(
                        "Failed to load repository version after insert for repositoryId=" + repositoryId));

        VersionFencingContext testContext = jobId == null ? null : new VersionFencingContext(jobId, null, 0);
        return evaluateAndAcquireLockedVersion(locked, testContext, ReindexMode.NORMAL_REUSE);
    }

    /**
     * Controlled, explicit retry operation resetting a {@code PARTIAL} or {@code FAILED} version back to
     * {@code PENDING} so a subsequent indexing job can re-run cleanly. Never resets a {@code READY} version
     * or a version actively held by an unexpired {@code RUNNING} worker.
     */
    @Transactional
    public boolean requestExplicitReindex(UUID repositoryVersionId) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        VersionStateSnapshot locked = lockVersionById(repositoryVersionId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Repository version not found: " + repositoryVersionId));

        if ("READY".equals(locked.indexStatus())) {
            throw new IllegalStateException(
                    "READY repository version is immutable and cannot be reset: " + repositoryVersionId);
        }

        Optional<UUID> activeOwner = findOtherLiveRunningOwner(repositoryVersionId, null);
        if (activeOwner.isPresent()) {
            throw new IllegalStateException(
                    "Cannot reindex repository version while active job holds ownership: " + activeOwner.get());
        }

        if ("PENDING".equals(locked.indexStatus())) {
            return false;
        }

        return jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'PENDING',
                    indexed_at = NULL
                WHERE id = ?
                  AND index_status IN ('PARTIAL', 'FAILED', 'INDEXING')
                """,
                repositoryVersionId) == 1;
    }

    /**
     * Test-only unfenced file inventory upsert preserved for non-worker persistence tests.
     * Production worker paths must invoke {@link #upsertDiscoveredFiles(UUID, List, VersionFencingContext)}.
     */
    @Transactional
    public void upsertDiscoveredFiles(UUID repositoryVersionId, List<DiscoveredFile> indexableFiles) {
        upsertDiscoveredFilesUnfencedForTesting(repositoryVersionId, indexableFiles);
    }

    @Transactional
    public void upsertDiscoveredFilesUnfencedForTesting(
            UUID repositoryVersionId,
            List<DiscoveredFile> indexableFiles) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(indexableFiles, "indexableFiles must not be null");
        performUpsertDiscoveredFiles(repositoryVersionId, indexableFiles);
    }

    @Transactional
    public void upsertDiscoveredFiles(
            UUID repositoryVersionId,
            List<DiscoveredFile> indexableFiles,
            VersionFencingContext fencing) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(indexableFiles, "indexableFiles must not be null");
        assertFencedOwnership(repositoryVersionId, fencing);
        performUpsertDiscoveredFiles(repositoryVersionId, indexableFiles);
    }

    private void performUpsertDiscoveredFiles(
            UUID repositoryVersionId,
            List<DiscoveredFile> indexableFiles) {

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

    /**
     * Non-locking pre-flight ownership verification executed before loading large symbol graphs or
     * running in-memory reference resolution. Does not hold row locks; protected persistence still
     * enforces {@link #assertFencedOwnership} atomically inside its write transaction.
     */
    @Transactional(readOnly = true)
    public void verifyOwnershipBeforeResolution(UUID repositoryVersionId, VersionFencingContext fencing) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        requireValidFencing(fencing);

        List<VersionStateSnapshot> versionRows = jdbcTemplate.query(
                "SELECT id, index_status, indexed_at FROM repository_versions WHERE id = ?",
                (rs, rowNum) -> mapSnapshot(rs),
                repositoryVersionId);
        if (versionRows.isEmpty()) {
            throw new JobOwnershipLostException(
                    "Repository version no longer exists: " + repositoryVersionId);
        }
        if ("READY".equals(versionRows.get(0).indexStatus())) {
            throw new JobOwnershipLostException(
                    "Repository version is already READY; refusing stale resolution versionId="
                            + repositoryVersionId);
        }

        Boolean leaseValid = jdbcTemplate.queryForObject(
                """
                SELECT count(*) = 1
                FROM analysis_jobs
                WHERE id = ?
                  AND worker_id = ?
                  AND status = 'RUNNING'
                  AND attempt_count = ?
                  AND (lease_expires_at IS NULL OR lease_expires_at >= clock_timestamp())
                """,
                Boolean.class,
                fencing.jobId(), fencing.workerId(), fencing.attemptCount());
        if (!Boolean.TRUE.equals(leaseValid)) {
            throw new JobOwnershipLostException(
                    "Stale worker lost lease ownership before reference resolution for jobId="
                            + fencing.jobId() + " workerId=" + fencing.workerId());
        }

        Optional<UUID> competing = findOtherLiveRunningOwner(repositoryVersionId, fencing.jobId());
        if (competing.isPresent()) {
            throw new JobOwnershipLostException(
                    "Repository version indexing ownership taken by jobId=" + competing.get());
        }
    }

    @Transactional
    public void assertFencedOwnership(UUID repositoryVersionId, VersionFencingContext fencing) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        requireValidFencing(fencing);

        VersionStateSnapshot locked = lockVersionById(repositoryVersionId)
                .orElseThrow(() -> new JobOwnershipLostException(
                        "Repository version no longer exists: " + repositoryVersionId));

        if ("READY".equals(locked.indexStatus())) {
            throw new JobOwnershipLostException(
                    "Repository version is already READY; refusing stale mutation versionId="
                            + repositoryVersionId);
        }

        assertActiveJobLease(fencing);

        Optional<UUID> competing = findOtherLiveRunningOwner(repositoryVersionId, fencing.jobId());
        if (competing.isPresent()) {
            throw new JobOwnershipLostException(
                    "Repository version indexing ownership taken by jobId=" + competing.get());
        }
    }

    @Transactional
    public void markVersionIndexing(UUID repositoryVersionId) {
        jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'INDEXING',
                    indexed_at = NULL
                WHERE id = ?
                  AND index_status <> 'READY'
                """,
                repositoryVersionId);
    }

    @Transactional
    public void markVersionReady(UUID repositoryVersionId) {
        jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'READY',
                    indexed_at = COALESCE(indexed_at, clock_timestamp())
                WHERE id = ?
                  AND index_status IN ('PENDING', 'INDEXING', 'READY')
                """,
                repositoryVersionId);
    }

    @Transactional
    public void markVersionReady(UUID repositoryVersionId, VersionFencingContext fencing) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        assertFencedOwnership(repositoryVersionId, fencing);
        int updated = jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'READY',
                    indexed_at = COALESCE(indexed_at, clock_timestamp())
                WHERE id = ?
                  AND index_status = 'INDEXING'
                """,
                repositoryVersionId);
        if (updated != 1) {
            throw new JobOwnershipLostException(
                    "Failed fenced READY transition for versionId=" + repositoryVersionId);
        }
    }

    @Transactional
    public void markVersionPartial(UUID repositoryVersionId) {
        jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'PARTIAL',
                    indexed_at = NULL
                WHERE id = ?
                  AND index_status <> 'READY'
                """,
                repositoryVersionId);
    }

    @Transactional
    public void markVersionPartial(UUID repositoryVersionId, VersionFencingContext fencing) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        assertFencedOwnership(repositoryVersionId, fencing);
        int updated = jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'PARTIAL',
                    indexed_at = NULL
                WHERE id = ?
                  AND index_status = 'INDEXING'
                """,
                repositoryVersionId);
        if (updated != 1) {
            throw new JobOwnershipLostException(
                    "Failed fenced PARTIAL transition for versionId=" + repositoryVersionId);
        }
    }

    @Transactional
    public void markVersionFailed(UUID repositoryVersionId) {
        jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'FAILED',
                    indexed_at = NULL
                WHERE id = ?
                  AND index_status IN ('PENDING', 'INDEXING')
                """,
                repositoryVersionId);
    }

    /**
     * Transitions a linked repository version to {@code FAILED} strictly when the specified terminal
     * job owns the failure and no newer worker owns the version. Locks {@code repository_versions}
     * before {@code analysis_jobs} consistently and never downgrades {@code READY} or {@code PARTIAL}.
     */
    @Transactional
    public boolean markVersionFailedForTerminalJob(
            UUID repositoryVersionId,
            UUID jobId,
            String workerId,
            int attemptCount) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(workerId, "workerId must not be null");

        Optional<VersionStateSnapshot> lockedVersion = lockVersionById(repositoryVersionId);
        if (lockedVersion.isEmpty()) {
            return false;
        }
        String currentStatus = lockedVersion.get().indexStatus();
        if (!"PENDING".equals(currentStatus) && !"INDEXING".equals(currentStatus)) {
            return false;
        }

        Optional<LockedJobRow> lockedJob = lockJobById(jobId);
        if (lockedJob.isEmpty()) {
            return false;
        }
        LockedJobRow job = lockedJob.get();
        if (!"FAILED".equals(job.status())
                || !Objects.equals(workerId, job.workerId())
                || job.attemptCount() != attemptCount) {
            return false;
        }

        if (findOtherLiveRunningOwner(repositoryVersionId, jobId).isPresent()) {
            return false;
        }

        return jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'FAILED',
                    indexed_at = NULL
                WHERE id = ?
                  AND index_status IN ('PENDING', 'INDEXING')
                """,
                repositoryVersionId) == 1;
    }

    public Optional<VersionStateSnapshot> findVersionState(UUID repositoryVersionId) {
        List<VersionStateSnapshot> rows = jdbcTemplate.query(
                "SELECT id, index_status, indexed_at FROM repository_versions WHERE id = ?",
                (rs, rowNum) -> mapSnapshot(rs),
                repositoryVersionId);
        return rows.stream().findFirst();
    }

    /**
     * Read-only lookup of a repository version id by repository and commit SHA without mutating
     * or creating any {@code repository_versions} row.
     */
    public Optional<UUID> findVersionId(UUID repositoryId, String commitSha) {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        Objects.requireNonNull(commitSha, "commitSha must not be null");
        List<UUID> rows = jdbcTemplate.query(
                "SELECT id FROM repository_versions WHERE repository_id = ? AND commit_sha = ?",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                repositoryId, commitSha);
        return rows.stream().findFirst();
    }

    /**
     * Acquires a PostgreSQL {@code FOR UPDATE} lock on the owning {@code analysis_jobs} row and
     * validates ownership and lease expiry via {@code clock_timestamp()} without touching any
     * {@code repository_versions} row. Must be called inside an active database transaction.
     */
    public void assertActiveJobLeaseOnly(VersionFencingContext fencing) {
        requireValidFencing(fencing);
        assertActiveJobLease(fencing);
    }

    private VersionAcquisitionResult evaluateAndAcquireLockedVersion(
            VersionStateSnapshot locked,
            VersionFencingContext fencing,
            ReindexMode mode) {
        UUID versionId = locked.id();
        String currentStatus = locked.indexStatus();

        if ("READY".equals(currentStatus)) {
            linkJobIfUnlinked(fencing, versionId);
            return new VersionAcquisitionResult(
                    versionId, currentStatus, "READY", VersionAcquisitionOutcome.REUSED_READY, null);
        }

        if ("PARTIAL".equals(currentStatus) && mode == ReindexMode.NORMAL_REUSE) {
            linkJobIfUnlinked(fencing, versionId);
            return new VersionAcquisitionResult(
                    versionId, currentStatus, "PARTIAL", VersionAcquisitionOutcome.REUSED_PARTIAL, null);
        }

        if ("FAILED".equals(currentStatus) && mode == ReindexMode.NORMAL_REUSE) {
            throw new PermanentJobFailureException(
                    "Repository version " + versionId + " is in FAILED state; explicit reindex is required");
        }

        UUID selfJobId = fencing != null ? fencing.jobId() : null;
        Optional<UUID> activeOwner = findOtherLiveRunningOwner(versionId, selfJobId);
        if (activeOwner.isPresent()) {
            return new VersionAcquisitionResult(
                    versionId,
                    currentStatus,
                    currentStatus,
                    VersionAcquisitionOutcome.CONCURRENT_INDEXING_IN_PROGRESS,
                    activeOwner.get());
        }

        jdbcTemplate.update(
                """
                UPDATE repository_versions
                SET index_status = 'INDEXING',
                    indexed_at = NULL
                WHERE id = ?
                  AND index_status <> 'READY'
                """,
                versionId);

        if (fencing != null && fencing.jobId() != null) {
            linkJobRepositoryVersion(fencing.jobId(), versionId);
        }

        return new VersionAcquisitionResult(
                versionId,
                currentStatus,
                "INDEXING",
                VersionAcquisitionOutcome.ACQUIRED_FOR_INDEXING,
                selfJobId);
    }

    private void linkJobIfUnlinked(VersionFencingContext fencing, UUID versionId) {
        if (fencing == null || fencing.jobId() == null) {
            return;
        }
        jdbcTemplate.update(
                """
                UPDATE analysis_jobs
                SET repository_version_id = ?
                WHERE id = ?
                  AND repository_version_id IS NULL
                """,
                versionId, fencing.jobId());
    }

    private Optional<VersionStateSnapshot> lockVersionByRepoAndSha(UUID repositoryId, String commitSha) {
        List<VersionStateSnapshot> rows = jdbcTemplate.query(
                """
                SELECT id, index_status, indexed_at
                FROM repository_versions
                WHERE repository_id = ? AND commit_sha = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> mapSnapshot(rs),
                repositoryId, commitSha);
        return rows.stream().findFirst();
    }

    private Optional<VersionStateSnapshot> lockVersionById(UUID repositoryVersionId) {
        List<VersionStateSnapshot> rows = jdbcTemplate.query(
                """
                SELECT id, index_status, indexed_at
                FROM repository_versions
                WHERE id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> mapSnapshot(rs),
                repositoryVersionId);
        return rows.stream().findFirst();
    }

    private Optional<UUID> findOtherLiveRunningOwner(UUID versionId, UUID selfJobId) {
        List<UUID> owners = jdbcTemplate.query(
                """
                SELECT aj.id
                FROM analysis_jobs aj
                WHERE aj.repository_version_id = ?
                  AND aj.status = 'RUNNING'
                  AND (?::uuid IS NULL OR aj.id <> ?)
                  AND (aj.lease_expires_at IS NULL OR aj.lease_expires_at >= clock_timestamp())
                ORDER BY aj.created_at ASC
                LIMIT 1
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                versionId, selfJobId, selfJobId);
        return owners.stream().findFirst();
    }

    private Optional<LockedJobRow> lockJobById(UUID jobId) {
        List<LockedJobRow> rows = jdbcTemplate.query(
                """
                SELECT status, worker_id, attempt_count
                FROM analysis_jobs
                WHERE id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new LockedJobRow(
                        rs.getString("status"),
                        rs.getString("worker_id"),
                        rs.getInt("attempt_count")),
                jobId);
        return rows.stream().findFirst();
    }

    private void assertActiveJobLease(VersionFencingContext fencing) {
        LockedJobRow jobRow = lockJobById(fencing.jobId())
                .orElseThrow(() -> new JobOwnershipLostException(
                        "Analysis job no longer exists: " + fencing.jobId()));
        if (!"RUNNING".equals(jobRow.status())
                || !Objects.equals(fencing.workerId(), jobRow.workerId())
                || jobRow.attemptCount() != fencing.attemptCount()) {
            throw new JobOwnershipLostException(
                    "Stale worker lost lease ownership for jobId=" + fencing.jobId()
                            + " workerId=" + fencing.workerId()
                            + " attemptCount=" + fencing.attemptCount());
        }

        Boolean leaseValid = jdbcTemplate.queryForObject(
                """
                SELECT (lease_expires_at IS NULL OR lease_expires_at >= clock_timestamp())
                FROM analysis_jobs
                WHERE id = ?
                  AND worker_id = ?
                  AND status = 'RUNNING'
                  AND attempt_count = ?
                """,
                Boolean.class,
                fencing.jobId(), fencing.workerId(), fencing.attemptCount());
        if (!Boolean.TRUE.equals(leaseValid)) {
            throw new JobOwnershipLostException(
                    "Worker lease expired for jobId=" + fencing.jobId()
                            + " workerId=" + fencing.workerId()
                            + " attemptCount=" + fencing.attemptCount());
        }
    }

    private static void requireValidFencing(VersionFencingContext fencing) {
        if (fencing == null
                || fencing.jobId() == null
                || fencing.workerId() == null
                || fencing.workerId().isBlank()
                || fencing.attemptCount() < 1) {
            throw new JobOwnershipLostException(
                    "Invalid worker fencing context: " + fencing);
        }
    }

    private record LockedJobRow(String status, String workerId, int attemptCount) {
    }

    private static VersionStateSnapshot mapSnapshot(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp ts = rs.getTimestamp("indexed_at");
        return new VersionStateSnapshot(
                rs.getObject("id", UUID.class),
                rs.getString("index_status"),
                ts != null ? ts.toInstant() : null);
    }
}
