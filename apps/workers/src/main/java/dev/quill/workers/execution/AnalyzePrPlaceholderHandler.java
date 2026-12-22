package dev.quill.workers.execution;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.discovery.RepositoryInventory;
import dev.quill.workers.diff.PullRequestDiffService;
import dev.quill.workers.discovery.FileDiscoveryResult;
import dev.quill.workers.ingestion.RepositoryIngestionService;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.ReindexMode;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionOutcome;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionResult;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerJobRepository.PrIngestionContext;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * {@link WorkerJobHandler} for {@code ANALYZE_PR} jobs executing early version acquisition/reuse,
 * workspace acquisition, file discovery, AST/symbol persistence, cross-file reference resolution,
 * and immutable three-dot PR diff change-set ingestion.
 */
@Component
public class AnalyzePrPlaceholderHandler implements WorkerJobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(AnalyzePrPlaceholderHandler.class);

    public static final String JOB_TYPE = "ANALYZE_PR";

    private final RepositoryIngestionService ingestionService;
    private final WorkerFileInventoryRepository fileInventoryRepository;
    private final RepositoryIndexingOrchestrator indexingOrchestrator;
    private final PullRequestDiffService pullRequestDiffService;

    public AnalyzePrPlaceholderHandler(
            RepositoryIngestionService ingestionService,
            WorkerFileInventoryRepository fileInventoryRepository,
            RepositoryIndexingOrchestrator indexingOrchestrator,
            PullRequestDiffService pullRequestDiffService) {
        this.ingestionService = Objects.requireNonNull(ingestionService, "ingestionService must not be null");
        this.fileInventoryRepository = Objects.requireNonNull(
                fileInventoryRepository, "fileInventoryRepository must not be null");
        this.indexingOrchestrator = Objects.requireNonNull(
                indexingOrchestrator, "indexingOrchestrator must not be null");
        this.pullRequestDiffService = Objects.requireNonNull(
                pullRequestDiffService, "pullRequestDiffService must not be null");
    }

    @Override
    public String supportedJobType() {
        return JOB_TYPE;
    }

    @Override
    public void execute(ClaimedWorkerJob job, BatchCancellationToken cancellationToken) {
        executeWithDiscoveryResult(job, cancellationToken);
    }

    public FileDiscoveryResult execute(ClaimedWorkerJob job) {
        return executeWithDiscoveryResult(job, new BatchCancellationToken());
    }

    private FileDiscoveryResult executeWithDiscoveryResult(
            ClaimedWorkerJob job,
            BatchCancellationToken cancellationToken) {
        Objects.requireNonNull(job, "job must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        PrIngestionContext ctx = ingestionService.requireValidPullRequestContext(job);
        VersionAcquisitionResult acquisition = fileInventoryRepository.acquireOrReuseVersionForIndexing(
                ctx.repositoryId(), ctx.headSha(), job.toFencingContext(), ReindexMode.NORMAL_REUSE);

        if (acquisition.outcome() == VersionAcquisitionOutcome.CONCURRENT_INDEXING_IN_PROGRESS) {
            throw new ConcurrentVersionIndexingException(
                    acquisition.repositoryVersionId(),
                    acquisition.activeOwnerJobId(),
                    "Concurrent indexing already in progress for repositoryVersionId="
                            + acquisition.repositoryVersionId());
        }

        boolean needIndexHead = acquisition.shouldIndex();
        boolean needDiff = !pullRequestDiffService.hasReusableChangeSet(ctx.revisionId());

        if (!needIndexHead && !needDiff) {
            LOG.info("Reusing existing repository version and PR change set for ANALYZE_PR "
                            + "jobId={} versionId={} status={}",
                    job.id(), acquisition.repositoryVersionId(), acquisition.currentStatus());
            return reusedDiscoveryResult(ctx, acquisition);
        }
        if (cancellationToken.isCancelled()) {
            throw new JobOwnershipLostException(
                    "Job cancelled or lease lost before workspace acquisition jobId=" + job.id());
        }

        try (var lease = ingestionService.acquireForPullRequestContext(ctx)) {
            FileDiscoveryResult discoveryResult = needIndexHead
                    ? indexingOrchestrator.indexWorkspace(job, lease, cancellationToken).discoveryResult()
                    : reusedDiscoveryResult(ctx, acquisition);
            if (needDiff) {
                pullRequestDiffService.computeAndPersist(job, ctx, lease, cancellationToken);
            }
            return discoveryResult;
        }
    }

    private static FileDiscoveryResult reusedDiscoveryResult(
            PrIngestionContext ctx,
            VersionAcquisitionResult acquisition) {
        RepositoryInventory emptyInventory = new RepositoryInventory(
                ctx.repositoryId(), ctx.headSha(), List.of(), 0, 0, 0, 0L);
        return new FileDiscoveryResult(
                ctx.repositoryId(),
                acquisition.repositoryVersionId(),
                ctx.headSha(),
                emptyInventory,
                true,
                acquisition.currentStatus());
    }
}
