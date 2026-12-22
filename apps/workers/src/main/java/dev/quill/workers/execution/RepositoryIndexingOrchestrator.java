package dev.quill.workers.execution;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.ast.BatchFileResult;
import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;
import dev.quill.engine.indexer.discovery.IndexabilityStatus;
import dev.quill.workers.ast.AstExtractionSummary;
import dev.quill.workers.ast.JavaAstExtractionService;
import dev.quill.workers.discovery.FileDiscoveryResult;
import dev.quill.workers.discovery.FileDiscoveryService;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.resolution.WorkerReferenceResolutionService;
import dev.quill.workers.resolution.WorkerReferenceResolutionService.ResolutionOutcome;
import dev.quill.workers.symbol.PersistingJavaAstChunkConsumer;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Shared non-transactional orchestration for workspace discovery, single-pass AST/symbol
 * persistence, deterministic reference resolution, and explicit {@code repository_versions}
 * lifecycle transitions under an active {@link PrWorkspaceLease}.
 */
@Service
public class RepositoryIndexingOrchestrator {

    private static final Logger LOG = LoggerFactory.getLogger(RepositoryIndexingOrchestrator.class);

    public record IndexingOutcome(
            FileDiscoveryResult discoveryResult,
            AstExtractionSummary astSummary,
            ResolutionOutcome resolutionOutcome,
            String versionIndexStatus) {
    }

    private final FileDiscoveryService fileDiscoveryService;
    private final WorkerFileInventoryRepository fileInventoryRepository;
    private final JavaAstExtractionService astExtractionService;
    private final PersistingJavaAstChunkConsumer symbolPersistingConsumer;
    private final WorkerReferenceResolutionService referenceResolutionService;
    private final MeterRegistry meterRegistry;

    public RepositoryIndexingOrchestrator(
            FileDiscoveryService fileDiscoveryService,
            WorkerFileInventoryRepository fileInventoryRepository,
            JavaAstExtractionService astExtractionService,
            PersistingJavaAstChunkConsumer symbolPersistingConsumer,
            WorkerReferenceResolutionService referenceResolutionService,
            MeterRegistry meterRegistry) {
        this.fileDiscoveryService = Objects.requireNonNull(
                fileDiscoveryService, "fileDiscoveryService must not be null");
        this.fileInventoryRepository = Objects.requireNonNull(
                fileInventoryRepository, "fileInventoryRepository must not be null");
        this.astExtractionService = Objects.requireNonNull(
                astExtractionService, "astExtractionService must not be null");
        this.symbolPersistingConsumer = Objects.requireNonNull(
                symbolPersistingConsumer, "symbolPersistingConsumer must not be null");
        this.referenceResolutionService = Objects.requireNonNull(
                referenceResolutionService, "referenceResolutionService must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    public IndexingOutcome indexWorkspace(
            ClaimedWorkerJob job,
            PrWorkspaceLease lease,
            BatchCancellationToken cancellationToken) {
        Objects.requireNonNull(job, "job must not be null");
        Objects.requireNonNull(lease, "lease must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        checkNotCancelled(job.id(), cancellationToken, "before file discovery");
        FileDiscoveryResult discoveryResult = fileDiscoveryService.discoverAndPersist(job, lease);
        checkNotCancelled(job.id(), cancellationToken, "after file discovery");
        if (discoveryResult.reused()) {
            meterRegistry.counter("quill.indexing.version.reused", "status", discoveryResult.versionIndexStatus())
                    .increment();
            LOG.info("Reused existing repository version jobId={} jobType={} repoId={} versionId={} "
                            + "headSha={} status={}",
                    job.id(),
                    job.jobType(),
                    discoveryResult.repositoryId(),
                    discoveryResult.repositoryVersionId(),
                    discoveryResult.commitSha(),
                    discoveryResult.versionIndexStatus());
            return new IndexingOutcome(
                    discoveryResult, null, null, discoveryResult.versionIndexStatus());
        }

        VersionFencingContext fencing = job.toFencingContext();
        List<ExtractedFileReferences> extractedReferences = new ArrayList<>();
        AstExtractionSummary astSummary = astExtractionService.extractWithReferences(
                job.id(),
                discoveryResult.repositoryVersionId(),
                lease,
                discoveryResult.inventory(),
                (context, batchResult) -> {
                    checkNotCancelled(job.id(), cancellationToken, "before persisting AST symbol chunk");
                    symbolPersistingConsumer.accept(context, batchResult, fencing);
                    for (BatchFileResult fileResult : batchResult.results()) {
                        if (fileResult.extractedReferences() != null) {
                            extractedReferences.add(fileResult.extractedReferences());
                        }
                    }
                },
                cancellationToken);

        if (cancellationToken.isCancelled() || astSummary.cancelled()) {
            throw new JobOwnershipLostException(
                    "Job cancelled or lease lost during AST extraction jobId=" + job.id());
        }

        if (astSummary.batchesProcessed() > 0 && astSummary.consumerFailures() >= astSummary.batchesProcessed()) {
            throw new IllegalStateException(
                    "All AST symbol persistence batches failed (" + astSummary.consumerFailures()
                            + "/" + astSummary.batchesProcessed() + ") for jobId=" + job.id());
        }

        ResolutionOutcome resolutionOutcome = referenceResolutionService.resolveAndPersist(
                discoveryResult.repositoryId(),
                discoveryResult.repositoryVersionId(),
                extractedReferences,
                fencing);

        checkNotCancelled(job.id(), cancellationToken, "before finalizing repository version status");

        long unreadableFiles = discoveryResult.inventory().files().stream()
                .filter(f -> f.indexabilityStatus() == IndexabilityStatus.SKIPPED_UNREADABLE)
                .count();
        boolean partial = astSummary.failedCount() > 0
                || astSummary.resourceLimitedCount() > 0
                || astSummary.cancelledCount() > 0
                || astSummary.consumerFailures() > 0
                || unreadableFiles > 0;

        String finalStatus;
        if (partial) {
            fileInventoryRepository.markVersionPartial(discoveryResult.repositoryVersionId(), fencing);
            finalStatus = "PARTIAL";
        } else {
            fileInventoryRepository.markVersionReady(discoveryResult.repositoryVersionId(), fencing);
            finalStatus = "READY";
        }

        meterRegistry.counter("quill.indexing.completed",
                "jobType", job.jobType(),
                "status", finalStatus).increment();

        LOG.info(
                "Completed indexing jobId={} jobType={} repoId={} versionId={} status={} "
                        + "headSha={} discovered={} indexable={} javaEligible={} parsed={} "
                        + "parsedErrors={} failedAst={} limitedAst={} consumerFailures={} unreadable={} "
                        + "refsTotal={} resolvedRefs={} edges={}",
                job.id(),
                job.jobType(),
                discoveryResult.repositoryId(),
                discoveryResult.repositoryVersionId(),
                finalStatus,
                discoveryResult.commitSha(),
                discoveryResult.inventory().totalDiscovered(),
                discoveryResult.inventory().indexableCount(),
                astSummary.eligibleJavaFiles(),
                astSummary.parsedCleanCount(),
                astSummary.parsedWithErrorsCount(),
                astSummary.failedCount(),
                astSummary.resourceLimitedCount(),
                astSummary.consumerFailures(),
                unreadableFiles,
                resolutionOutcome.summary().totalReferences(),
                resolutionOutcome.summary().resolvedCount(),
                resolutionOutcome.persistenceResult().edgesPersisted());

        return new IndexingOutcome(discoveryResult, astSummary, resolutionOutcome, finalStatus);
    }

    private void checkNotCancelled(UUID jobId, BatchCancellationToken cancellationToken, String stage) {
        if (cancellationToken.isCancelled()) {
            throw new JobOwnershipLostException(
                    "Job cancelled or lease lost " + stage + " jobId=" + jobId);
        }
    }
}
