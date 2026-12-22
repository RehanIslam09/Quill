package dev.quill.workers.persistence;

import dev.quill.engine.indexer.diff.DiffFileChange;
import dev.quill.engine.indexer.diff.DiffHunk;
import dev.quill.engine.indexer.diff.DiffLimits;
import dev.quill.engine.indexer.diff.MergeBaseStrategy;
import dev.quill.engine.indexer.diff.ThreeDotDiffResult;
import dev.quill.workers.execution.JobOwnershipLostException;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerJobRepository.PrIngestionContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists immutable three-dot PR change sets, changed files, and normalized diff hunks
 * under PostgreSQL {@code FOR UPDATE} worker ownership fencing.
 *
 * <p>Historical {@code PARTIAL} change sets remain preserved when subsequent runs use updated
 * {@link DiffLimits} (creating a new linked change-set record via {@code supersedes_change_set_id}),
 * while {@code analysis_jobs} serves as the single authoritative failure record.
 */
@Repository
public class WorkerChangeSetPersistenceRepository {

    public static final String STRATEGY_THREE_DOT_MERGE_BASE = "THREE_DOT_MERGE_BASE";
    public static final String IDENTITY_VERSION_PREFIX = "quill-diff-v2:";

    private final JdbcTemplate jdbcTemplate;
    private final WorkerFileInventoryRepository fileInventoryRepository;

    public WorkerChangeSetPersistenceRepository(
            JdbcTemplate jdbcTemplate,
            WorkerFileInventoryRepository fileInventoryRepository) {
        this.jdbcTemplate = jdbcTemplate;
        this.fileInventoryRepository = fileInventoryRepository;
    }

    public boolean hasReusableChangeSet(
            UUID pullRequestRevisionId,
            String algorithmVersion,
            String limitsFingerprint) {
        Objects.requireNonNull(pullRequestRevisionId, "pullRequestRevisionId must not be null");
        Objects.requireNonNull(algorithmVersion, "algorithmVersion must not be null");
        Objects.requireNonNull(limitsFingerprint, "limitsFingerprint must not be null");
        Boolean exists = jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1
                    FROM pull_request_change_sets
                    WHERE pull_request_revision_id = ?
                      AND algorithm_version = ?
                      AND (status = 'COMPLETED' OR (status = 'PARTIAL' AND limits_fingerprint = ?))
                )
                """,
                Boolean.class,
                pullRequestRevisionId, algorithmVersion, limitsFingerprint);
        return Boolean.TRUE.equals(exists);
    }

    public Optional<PersistedChangeSetSummary> findLatestReusableChangeSet(
            UUID pullRequestRevisionId,
            String algorithmVersion,
            String limitsFingerprint) {
        Objects.requireNonNull(pullRequestRevisionId, "pullRequestRevisionId must not be null");
        Objects.requireNonNull(algorithmVersion, "algorithmVersion must not be null");
        Objects.requireNonNull(limitsFingerprint, "limitsFingerprint must not be null");
        List<PersistedChangeSetSummary> rows = jdbcTemplate.query(
                """
                SELECT id, change_set_key, merge_base_sha, merge_base_strategy, limits_fingerprint,
                       status, total_files_changed, total_hunks, truncated, truncation_reason
                FROM pull_request_change_sets
                WHERE pull_request_revision_id = ?
                  AND algorithm_version = ?
                  AND (status = 'COMPLETED' OR (status = 'PARTIAL' AND limits_fingerprint = ?))
                ORDER BY CASE WHEN status = 'COMPLETED' THEN 0 ELSE 1 END ASC, created_at DESC
                LIMIT 1
                """,
                (rs, rowNum) -> new PersistedChangeSetSummary(
                        rs.getObject("id", UUID.class),
                        rs.getString("change_set_key"),
                        rs.getString("merge_base_sha"),
                        rs.getString("merge_base_strategy"),
                        rs.getString("limits_fingerprint"),
                        rs.getString("status"),
                        rs.getInt("total_files_changed"),
                        rs.getInt("total_hunks"),
                        rs.getBoolean("truncated"),
                        rs.getString("truncation_reason")),
                pullRequestRevisionId, algorithmVersion, limitsFingerprint);
        return rows.stream().findFirst();
    }

    @Transactional
    public PersistedChangeSetResult persistChangeSet(
            PrIngestionContext context,
            UUID baseRepositoryVersionId,
            UUID headRepositoryVersionId,
            ThreeDotDiffResult diffResult,
            DiffLimits limits,
            VersionFencingContext fencing,
            BooleanSupplier cancellationCheck) {
        Objects.requireNonNull(context, "context must not be null");
        Objects.requireNonNull(diffResult, "diffResult must not be null");
        Objects.requireNonNull(limits, "limits must not be null");
        Objects.requireNonNull(cancellationCheck, "cancellationCheck must not be null");

        String limitsFingerprint = limits.limitsFingerprint();
        int persistenceBatchSize = limits.persistenceBatchSize();

        // 1. Acquire FOR UPDATE lock on analysis_jobs and validate active lease via clock_timestamp()
        fileInventoryRepository.assertActiveJobLeaseOnly(fencing);

        if (cancellationCheck.getAsBoolean()) {
            throw new JobOwnershipLostException(
                    "Job cancelled or lease lost prior to change-set persistence jobId=" + fencing.jobId());
        }

        // 2. Lock pull_request_revisions row to serialize concurrent writers and verify composite ownership
        lockAndVerifyRevision(context);

        // 3. Preserve any existing COMPLETED row unconditionally (regardless of limits changes)
        Optional<LockedChangeSetRow> existingCompleted = findCompletedForUpdate(
                context.revisionId(), diffResult.mergeBaseSha(), diffResult.algorithmVersion());
        if (existingCompleted.isPresent()) {
            LockedChangeSetRow row = existingCompleted.get();
            return new PersistedChangeSetResult(
                    row.id(),
                    row.changeSetKey(),
                    row.status(),
                    true,
                    row.totalFilesChanged(),
                    row.totalHunks(),
                    row.truncated(),
                    row.truncationReason(),
                    row.supersedesChangeSetId());
        }

        // 4. Check same-configuration (limits_fingerprint) row: reuse PARTIAL idempotently;
        //    only replace FAILED/PENDING incomplete attempts.
        Optional<LockedChangeSetRow> sameLimitsExisting = findForUpdateByLimits(
                context.revisionId(), diffResult.mergeBaseSha(), diffResult.algorithmVersion(), limitsFingerprint);
        if (sameLimitsExisting.isPresent()) {
            LockedChangeSetRow row = sameLimitsExisting.get();
            if ("PARTIAL".equals(row.status())) {
                return new PersistedChangeSetResult(
                        row.id(),
                        row.changeSetKey(),
                        row.status(),
                        true,
                        row.totalFilesChanged(),
                        row.totalHunks(),
                        row.truncated(),
                        row.truncationReason(),
                        row.supersedesChangeSetId());
            }
            jdbcTemplate.update("DELETE FROM pull_request_change_sets WHERE id = ?", row.id());
        }

        // 5. Link to latest prior historical PARTIAL change set (if any) without deleting it!
        UUID supersedesChangeSetId = findLatestPartialIdForUpdate(
                context.revisionId(), diffResult.mergeBaseSha(), diffResult.algorithmVersion())
                .orElse(null);

        String changeSetKey = computeChangeSetKey(
                context.repositoryId(),
                context.pullRequestId(),
                context.revisionId(),
                diffResult.baseSha(),
                diffResult.headSha(),
                diffResult.mergeBaseSha(),
                diffResult.mergeBaseStrategy(),
                diffResult.algorithmVersion(),
                limitsFingerprint);

        UUID changeSetId = UUID.randomUUID();
        String targetStatus = diffResult.partial() ? "PARTIAL" : "COMPLETED";
        Instant now = Instant.now();

        jdbcTemplate.update(
                """
                INSERT INTO pull_request_change_sets (
                    id, repository_id, pull_request_id, pull_request_revision_id,
                    analysis_job_id, change_set_key, base_sha, head_sha, merge_base_sha,
                    merge_base_count, merge_base_strategy, diff_strategy, algorithm_version,
                    limits_fingerprint, supersedes_change_set_id,
                    base_repository_version_id, head_repository_version_id, status,
                    total_files_discovered, total_files_changed, total_additions,
                    total_deletions, total_hunks, total_patch_bytes,
                    binary_file_count, unsupported_file_count, truncated, truncation_reason,
                    created_at, completed_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                )
                """,
                changeSetId,
                context.repositoryId(),
                context.pullRequestId(),
                context.revisionId(),
                fencing.jobId(),
                changeSetKey,
                diffResult.baseSha(),
                diffResult.headSha(),
                diffResult.mergeBaseSha(),
                diffResult.mergeBaseCount(),
                diffResult.mergeBaseStrategy().name(),
                STRATEGY_THREE_DOT_MERGE_BASE,
                diffResult.algorithmVersion(),
                limitsFingerprint,
                supersedesChangeSetId,
                baseRepositoryVersionId,
                headRepositoryVersionId,
                targetStatus,
                diffResult.totalFilesDiscovered(),
                diffResult.filesChangedCount(),
                diffResult.totalAdditions(),
                diffResult.totalDeletions(),
                diffResult.totalHunks(),
                diffResult.totalPatchBytes(),
                diffResult.binaryFileCount(),
                diffResult.unsupportedFileCount(),
                diffResult.partial(),
                diffResult.truncationReason(),
                Timestamp.from(now),
                Timestamp.from(now));

        List<FileInsertRow> fileRows = new ArrayList<>(diffResult.files().size());
        List<HunkInsertRow> hunkRows = new ArrayList<>(diffResult.totalHunks());
        for (DiffFileChange file : diffResult.files()) {
            UUID fileRowId = UUID.randomUUID();
            fileRows.add(new FileInsertRow(fileRowId, file));
            for (DiffHunk hunk : file.hunks()) {
                hunkRows.add(new HunkInsertRow(UUID.randomUUID(), fileRowId, hunk));
            }
        }

        insertFileBatches(context, changeSetId, fileRows, persistenceBatchSize, cancellationCheck, fencing);
        insertHunkBatches(context, changeSetId, hunkRows, persistenceBatchSize, cancellationCheck, fencing);

        return new PersistedChangeSetResult(
                changeSetId,
                changeSetKey,
                targetStatus,
                false,
                diffResult.filesChangedCount(),
                diffResult.totalHunks(),
                diffResult.partial(),
                diffResult.truncationReason(),
                supersedesChangeSetId);
    }

    public static String computeChangeSetKey(
            UUID repositoryId,
            UUID pullRequestId,
            UUID pullRequestRevisionId,
            String baseSha,
            String headSha,
            String mergeBaseSha,
            MergeBaseStrategy mergeBaseStrategy,
            String algorithmVersion,
            String limitsFingerprint) {
        String raw = IDENTITY_VERSION_PREFIX
                + Objects.requireNonNull(repositoryId, "repositoryId must not be null") + ":"
                + Objects.requireNonNull(pullRequestId, "pullRequestId must not be null") + ":"
                + Objects.requireNonNull(pullRequestRevisionId, "pullRequestRevisionId must not be null") + ":"
                + Objects.requireNonNull(baseSha, "baseSha must not be null") + ":"
                + Objects.requireNonNull(headSha, "headSha must not be null") + ":"
                + Objects.requireNonNull(mergeBaseSha, "mergeBaseSha must not be null") + ":"
                + Objects.requireNonNull(mergeBaseStrategy, "mergeBaseStrategy must not be null").name() + ":"
                + Objects.requireNonNull(algorithmVersion, "algorithmVersion must not be null") + ":"
                + Objects.requireNonNull(limitsFingerprint, "limitsFingerprint must not be null");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private void lockAndVerifyRevision(PrIngestionContext context) {
        List<UUID> locked = jdbcTemplate.query(
                """
                SELECT id
                FROM pull_request_revisions
                WHERE id = ?
                  AND pull_request_id = ?
                  AND repository_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                context.revisionId(), context.pullRequestId(), context.repositoryId());
        if (locked.isEmpty()) {
            throw new IllegalStateException(
                    "Pull request revision does not match repository/PR ownership: " + context.revisionId());
        }
    }

    private Optional<LockedChangeSetRow> findCompletedForUpdate(
            UUID pullRequestRevisionId,
            String mergeBaseSha,
            String algorithmVersion) {
        List<LockedChangeSetRow> rows = jdbcTemplate.query(
                """
                SELECT id, change_set_key, status, total_files_changed, total_hunks,
                       truncated, truncation_reason, supersedes_change_set_id
                FROM pull_request_change_sets
                WHERE pull_request_revision_id = ?
                  AND merge_base_sha = ?
                  AND algorithm_version = ?
                  AND status = 'COMPLETED'
                FOR UPDATE
                """,
                (rs, rowNum) -> mapLockedRow(rs),
                pullRequestRevisionId, mergeBaseSha, algorithmVersion);
        return rows.stream().findFirst();
    }

    private Optional<LockedChangeSetRow> findForUpdateByLimits(
            UUID pullRequestRevisionId,
            String mergeBaseSha,
            String algorithmVersion,
            String limitsFingerprint) {
        List<LockedChangeSetRow> rows = jdbcTemplate.query(
                """
                SELECT id, change_set_key, status, total_files_changed, total_hunks,
                       truncated, truncation_reason, supersedes_change_set_id
                FROM pull_request_change_sets
                WHERE pull_request_revision_id = ?
                  AND merge_base_sha = ?
                  AND algorithm_version = ?
                  AND limits_fingerprint = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> mapLockedRow(rs),
                pullRequestRevisionId, mergeBaseSha, algorithmVersion, limitsFingerprint);
        return rows.stream().findFirst();
    }

    private Optional<UUID> findLatestPartialIdForUpdate(
            UUID pullRequestRevisionId,
            String mergeBaseSha,
            String algorithmVersion) {
        List<UUID> rows = jdbcTemplate.query(
                """
                SELECT id
                FROM pull_request_change_sets
                WHERE pull_request_revision_id = ?
                  AND merge_base_sha = ?
                  AND algorithm_version = ?
                  AND status = 'PARTIAL'
                ORDER BY created_at DESC
                LIMIT 1
                FOR UPDATE
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                pullRequestRevisionId, mergeBaseSha, algorithmVersion);
        return rows.stream().findFirst();
    }

    private static LockedChangeSetRow mapLockedRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new LockedChangeSetRow(
                rs.getObject("id", UUID.class),
                rs.getString("change_set_key"),
                rs.getString("status"),
                rs.getInt("total_files_changed"),
                rs.getInt("total_hunks"),
                rs.getBoolean("truncated"),
                rs.getString("truncation_reason"),
                rs.getObject("supersedes_change_set_id", UUID.class));
    }

    private void insertFileBatches(
            PrIngestionContext context,
            UUID changeSetId,
            List<FileInsertRow> fileRows,
            int batchSize,
            BooleanSupplier cancellationCheck,
            VersionFencingContext fencing) {
        if (fileRows.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO pull_request_files (
                    id, repository_id, change_set_id, pull_request_revision_id,
                    file_index, file_path, previous_path, change_type, language,
                    old_file_mode, new_file_mode, old_blob_sha, new_blob_sha,
                    rename_score, is_binary, is_unsupported, unsupported_reason,
                    additions, deletions, hunks_truncated, patch_bytes
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        for (int start = 0; start < fileRows.size(); start += batchSize) {
            if (cancellationCheck.getAsBoolean()) {
                throw new JobOwnershipLostException(
                        "Job cancelled during change-set file persistence jobId=" + fencing.jobId());
            }
            int end = Math.min(fileRows.size(), start + batchSize);
            List<FileInsertRow> chunk = fileRows.subList(start, end);
            jdbcTemplate.batchUpdate(sql, chunk, chunk.size(), (ps, row) -> {
                DiffFileChange f = row.change();
                ps.setObject(1, row.id());
                ps.setObject(2, context.repositoryId());
                ps.setObject(3, changeSetId);
                ps.setObject(4, context.revisionId());
                ps.setInt(5, f.fileIndex());
                ps.setString(6, f.filePath());
                ps.setString(7, f.previousPath());
                ps.setString(8, f.changeType().name());
                ps.setString(9, f.language());
                ps.setString(10, f.oldFileMode());
                ps.setString(11, f.newFileMode());
                ps.setString(12, f.oldBlobSha());
                ps.setString(13, f.newBlobSha());
                if (f.renameScore() != null) {
                    ps.setInt(14, f.renameScore());
                } else {
                    ps.setNull(14, Types.INTEGER);
                }
                ps.setBoolean(15, f.binary());
                ps.setBoolean(16, f.unsupported());
                ps.setString(17, f.unsupportedReason());
                ps.setInt(18, f.additions());
                ps.setInt(19, f.deletions());
                ps.setBoolean(20, f.hunksTruncated());
                ps.setInt(21, f.patchBytes());
            });
        }
    }

    private void insertHunkBatches(
            PrIngestionContext context,
            UUID changeSetId,
            List<HunkInsertRow> hunkRows,
            int batchSize,
            BooleanSupplier cancellationCheck,
            VersionFencingContext fencing) {
        if (hunkRows.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO pull_request_file_hunks (
                    id, repository_id, change_set_id, pull_request_file_id,
                    hunk_index, hunk_key, old_start_line, old_line_count,
                    new_start_line, new_line_count, hunk_header, patch_excerpt,
                    patch_bytes, old_missing_eof_newline, new_missing_eof_newline,
                    truncated, truncation_reason
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        for (int start = 0; start < hunkRows.size(); start += batchSize) {
            if (cancellationCheck.getAsBoolean()) {
                throw new JobOwnershipLostException(
                        "Job cancelled during change-set hunk persistence jobId=" + fencing.jobId());
            }
            int end = Math.min(hunkRows.size(), start + batchSize);
            List<HunkInsertRow> chunk = hunkRows.subList(start, end);
            jdbcTemplate.batchUpdate(sql, chunk, chunk.size(), (ps, row) -> {
                DiffHunk h = row.hunk();
                ps.setObject(1, row.id());
                ps.setObject(2, context.repositoryId());
                ps.setObject(3, changeSetId);
                ps.setObject(4, row.fileRowId());
                ps.setInt(5, h.hunkIndex());
                ps.setString(6, h.hunkKey());
                ps.setInt(7, h.oldStartLine());
                ps.setInt(8, h.oldLineCount());
                ps.setInt(9, h.newStartLine());
                ps.setInt(10, h.newLineCount());
                ps.setString(11, h.hunkHeader());
                ps.setString(12, h.patchExcerpt());
                ps.setInt(13, h.patchBytes());
                ps.setBoolean(14, h.oldMissingNewlineAtEof());
                ps.setBoolean(15, h.newMissingNewlineAtEof());
                ps.setBoolean(16, h.truncated());
                ps.setString(17, h.truncationReason());
            });
        }
    }

    private record LockedChangeSetRow(
            UUID id,
            String changeSetKey,
            String status,
            int totalFilesChanged,
            int totalHunks,
            boolean truncated,
            String truncationReason,
            UUID supersedesChangeSetId) {
    }

    private record FileInsertRow(UUID id, DiffFileChange change) {
    }

    private record HunkInsertRow(UUID id, UUID fileRowId, DiffHunk hunk) {
    }

    public record PersistedChangeSetSummary(
            UUID changeSetId,
            String changeSetKey,
            String mergeBaseSha,
            String mergeBaseStrategy,
            String limitsFingerprint,
            String status,
            int filesChangedCount,
            int totalHunks,
            boolean truncated,
            String truncationReason) {
    }

    public record PersistedChangeSetResult(
            UUID changeSetId,
            String changeSetKey,
            String status,
            boolean reused,
            int filesChangedCount,
            int totalHunks,
            boolean truncated,
            String truncationReason,
            UUID supersedesChangeSetId) {
    }
}
