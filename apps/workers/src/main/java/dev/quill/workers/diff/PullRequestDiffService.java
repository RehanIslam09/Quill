package dev.quill.workers.diff;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.diff.DiffComputationException;
import dev.quill.engine.indexer.diff.DiffLimits;
import dev.quill.engine.indexer.diff.ThreeDotDiffResult;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.workers.execution.JobOwnershipLostException;
import dev.quill.workers.execution.PermanentJobFailureException;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import dev.quill.workers.persistence.WorkerChangeSetPersistenceRepository;
import dev.quill.workers.persistence.WorkerChangeSetPersistenceRepository.PersistedChangeSetResult;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerJobRepository.PrIngestionContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Coordinates bounded three-dot PR diff computation inside an acquired PR workspace lease
 * and persists immutable change sets with bounded Micrometer telemetry.
 */
@Service
public class PullRequestDiffService {

    private static final Logger LOG = LoggerFactory.getLogger(PullRequestDiffService.class);

    private final WorkerFileInventoryRepository fileInventoryRepository;
    private final WorkerChangeSetPersistenceRepository changeSetPersistenceRepository;
    private final DiffLimits diffLimits;
    private final MeterRegistry meterRegistry;

    public PullRequestDiffService(
            WorkerFileInventoryRepository fileInventoryRepository,
            WorkerChangeSetPersistenceRepository changeSetPersistenceRepository,
            DiffLimits diffLimits,
            MeterRegistry meterRegistry) {
        this.fileInventoryRepository = Objects.requireNonNull(
                fileInventoryRepository, "fileInventoryRepository must not be null");
        this.changeSetPersistenceRepository = Objects.requireNonNull(
                changeSetPersistenceRepository, "changeSetPersistenceRepository must not be null");
        this.diffLimits = Objects.requireNonNull(diffLimits, "diffLimits must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    public boolean hasReusableChangeSet(UUID pullRequestRevisionId) {
        return changeSetPersistenceRepository.hasReusableChangeSet(
                pullRequestRevisionId,
                ThreeDotDiffResult.ALGORITHM_VERSION,
                diffLimits.limitsFingerprint());
    }

    public PersistedChangeSetResult computeAndPersist(
            ClaimedWorkerJob job,
            PrIngestionContext context,
            PrWorkspaceLease lease,
            BatchCancellationToken cancellationToken) {
        Objects.requireNonNull(job, "job must not be null");
        Objects.requireNonNull(context, "context must not be null");
        Objects.requireNonNull(lease, "lease must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        if (cancellationToken.isCancelled()) {
            throw new JobOwnershipLostException(
                    "Job cancelled or lease lost before diff computation jobId=" + job.id());
        }

        String limitsFingerprint = diffLimits.limitsFingerprint();
        Optional<WorkerChangeSetPersistenceRepository.PersistedChangeSetSummary> existing =
                changeSetPersistenceRepository.findLatestReusableChangeSet(
                        context.revisionId(), ThreeDotDiffResult.ALGORITHM_VERSION, limitsFingerprint);
        if (existing.isPresent()) {
            var summary = existing.get();
            return new PersistedChangeSetResult(
                    summary.changeSetId(),
                    summary.changeSetKey(),
                    summary.status(),
                    true,
                    summary.filesChangedCount(),
                    summary.totalHunks(),
                    summary.truncated(),
                    summary.truncationReason(),
                    null);
        }

        ThreeDotDiffResult diffResult;
        try {
            diffResult = lease.workspaceLease().computeThreeDotDiff(
                    context.baseSha(),
                    context.headSha(),
                    diffLimits,
                    cancellationToken::isCancelled);
        } catch (DiffComputationException ex) {
            Counter.builder("quill.diff.changeset.failed")
                    .tag("failure_kind", ex.getFailureKind().name())
                    .register(meterRegistry)
                    .increment();
            throw translateDiffException(job, ex);
        }

        UUID baseVersionId = fileInventoryRepository
                .findVersionId(context.repositoryId(), context.baseSha())
                .orElse(null);
        UUID headVersionId = fileInventoryRepository
                .findVersionId(context.repositoryId(), context.headSha())
                .orElse(null);

        PersistedChangeSetResult persisted = changeSetPersistenceRepository.persistChangeSet(
                context,
                baseVersionId,
                headVersionId,
                diffResult,
                diffLimits,
                job.toFencingContext(),
                cancellationToken::isCancelled);

        recordMetrics(diffResult, persisted);

        LOG.info("Persisted PR change set jobId={} revisionId={} status={} filesChanged={} hunks={} truncated={}",
                job.id(),
                context.revisionId(),
                persisted.status(),
                persisted.filesChangedCount(),
                persisted.totalHunks(),
                persisted.truncated());
        return persisted;
    }

    private static RuntimeException translateDiffException(ClaimedWorkerJob job, DiffComputationException ex) {
        return switch (ex.getFailureKind()) {
            case CANCELLED -> new JobOwnershipLostException(
                    "PR diff cancelled or lease lost jobId=" + job.id());
            case TIMEOUT -> new RepositoryIngestionException(
                    RepositoryIngestionException.FailureKind.LOCK_TIMEOUT,
                    "Retryable PR diff computation timeout",
                    ex);
            case IO_ERROR -> new RepositoryIngestionException(
                    RepositoryIngestionException.FailureKind.IO_ERROR,
                    "Retryable PR diff computation I/O error",
                    ex);
            case INVALID_REVISION, REVISION_NOT_FOUND, NO_MERGE_BASE,
                    CRISS_CROSS_MERGE_BASE_FAILED, CORRUPT_OBJECT ->
                    new PermanentJobFailureException(
                            "Non-retryable PR diff failure (" + ex.getFailureKind() + "): " + ex.getMessage(),
                            ex);
        };
    }

    private void recordMetrics(ThreeDotDiffResult diffResult, PersistedChangeSetResult persisted) {
        Timer.builder("quill.diff.duration")
                .register(meterRegistry)
                .record(diffResult.durationMillis(), TimeUnit.MILLISECONDS);
        Timer.builder("quill.diff.rename_detection.duration")
                .register(meterRegistry)
                .record(diffResult.renameDetectionMillis(), TimeUnit.MILLISECONDS);
        DistributionSummary.builder("quill.diff.files.changed")
                .register(meterRegistry)
                .record(diffResult.filesChangedCount());
        DistributionSummary.builder("quill.diff.patch.bytes")
                .register(meterRegistry)
                .record(diffResult.totalPatchBytes());
        Counter.builder("quill.diff.hunks.total")
                .register(meterRegistry)
                .increment(diffResult.totalHunks());
        Counter.builder("quill.diff.files.binary")
                .register(meterRegistry)
                .increment(diffResult.binaryFileCount());
        Counter.builder("quill.diff.changeset.completed")
                .tag("status", persisted.status())
                .register(meterRegistry)
                .increment();
        if (persisted.truncated()) {
            String reason = persisted.truncationReason() != null ? persisted.truncationReason() : "UNKNOWN";
            Counter.builder("quill.diff.changeset.partial")
                    .tag("reason", reason)
                    .register(meterRegistry)
                    .increment();
        }
    }
}
