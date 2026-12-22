package dev.quill.workers.execution;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.workers.ingestion.RepositoryIngestionService;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.ReindexMode;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionOutcome;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionResult;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerJobRepository.RepositoryIndexContext;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * {@link WorkerJobHandler} for {@code INDEX_REPOSITORY} jobs created during repository onboarding
 * or branch re-indexing.
 */
@Component
public class IndexRepositoryHandler implements WorkerJobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(IndexRepositoryHandler.class);

    public static final String JOB_TYPE = "INDEX_REPOSITORY";

    private final RepositoryIngestionService ingestionService;
    private final WorkerFileInventoryRepository fileInventoryRepository;
    private final RepositoryIndexingOrchestrator indexingOrchestrator;

    public IndexRepositoryHandler(
            RepositoryIngestionService ingestionService,
            WorkerFileInventoryRepository fileInventoryRepository,
            RepositoryIndexingOrchestrator indexingOrchestrator) {
        this.ingestionService = Objects.requireNonNull(ingestionService, "ingestionService must not be null");
        this.fileInventoryRepository = Objects.requireNonNull(
                fileInventoryRepository, "fileInventoryRepository must not be null");
        this.indexingOrchestrator = Objects.requireNonNull(
                indexingOrchestrator, "indexingOrchestrator must not be null");
    }

    @Override
    public String supportedJobType() {
        return JOB_TYPE;
    }

    @Override
    public void execute(ClaimedWorkerJob job, BatchCancellationToken cancellationToken) {
        Objects.requireNonNull(job, "job must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        RepositoryIndexContext context = ingestionService.requireValidRepositoryIndexContext(job);
        VersionAcquisitionResult acquisition = fileInventoryRepository.acquireExistingVersionForIndexing(
                context.repositoryVersionId(), job.toFencingContext(), ReindexMode.NORMAL_REUSE);
        if (acquisition.outcome() == VersionAcquisitionOutcome.CONCURRENT_INDEXING_IN_PROGRESS) {
            throw new ConcurrentVersionIndexingException(
                    acquisition.repositoryVersionId(),
                    acquisition.activeOwnerJobId(),
                    "Concurrent indexing already in progress for repositoryVersionId="
                            + acquisition.repositoryVersionId());
        }
        if (!acquisition.shouldIndex()) {
            LOG.info("Reusing existing repository version for INDEX_REPOSITORY jobId={} versionId={} status={}",
                    job.id(), acquisition.repositoryVersionId(), acquisition.currentStatus());
            return;
        }

        try (var lease = ingestionService.acquireForRepositoryIndexJob(job, context)) {
            indexingOrchestrator.indexWorkspace(job, lease, cancellationToken);
        }
    }
}
