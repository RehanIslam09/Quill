package dev.quill.workers.execution;

import dev.quill.engine.indexer.ast.BatchFileResult;
import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;
import dev.quill.workers.ast.AstExtractionSummary;
import dev.quill.workers.ast.JavaAstExtractionService;
import dev.quill.workers.discovery.FileDiscoveryResult;
import dev.quill.workers.discovery.FileDiscoveryService;
import dev.quill.workers.ingestion.RepositoryIngestionService;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.resolution.WorkerReferenceResolutionService;
import dev.quill.workers.resolution.WorkerReferenceResolutionService.ResolutionOutcome;
import dev.quill.workers.symbol.PersistingJavaAstChunkConsumer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * ANALYZE_PR handler executing Phase 2A workspace acquisition (holding {@code PrWorkspaceLease}),
 * Phase 2B file discovery and inventory persistence, Phase 2C/2D single-pass Java AST and symbol
 * persistence, and Phase 2E.3 deterministic cross-file reference resolution and edge persistence.
 */
@Component
public class AnalyzePrPlaceholderHandler {

    private static final Logger LOG = LoggerFactory.getLogger(AnalyzePrPlaceholderHandler.class);

    private final RepositoryIngestionService ingestionService;
    private final FileDiscoveryService fileDiscoveryService;
    private final JavaAstExtractionService astExtractionService;
    private final PersistingJavaAstChunkConsumer symbolPersistingConsumer;
    private final WorkerReferenceResolutionService referenceResolutionService;

    public AnalyzePrPlaceholderHandler(
            RepositoryIngestionService ingestionService,
            FileDiscoveryService fileDiscoveryService,
            JavaAstExtractionService astExtractionService,
            PersistingJavaAstChunkConsumer symbolPersistingConsumer,
            WorkerReferenceResolutionService referenceResolutionService) {
        this.ingestionService = Objects.requireNonNull(ingestionService, "ingestionService must not be null");
        this.fileDiscoveryService = Objects.requireNonNull(
                fileDiscoveryService, "fileDiscoveryService must not be null");
        this.astExtractionService = Objects.requireNonNull(
                astExtractionService, "astExtractionService must not be null");
        this.symbolPersistingConsumer = Objects.requireNonNull(
                symbolPersistingConsumer, "symbolPersistingConsumer must not be null");
        this.referenceResolutionService = Objects.requireNonNull(
                referenceResolutionService, "referenceResolutionService must not be null");
    }

    public FileDiscoveryResult execute(ClaimedWorkerJob job) {
        try (var lease = ingestionService.acquireForPullRequestJob(job)) {
            FileDiscoveryResult result = fileDiscoveryService.discoverAndPersist(job.id(), lease);
            List<ExtractedFileReferences> extractedReferences = new ArrayList<>();
            AstExtractionSummary astSummary = astExtractionService.extractWithReferences(
                    job.id(),
                    result.repositoryVersionId(),
                    lease,
                    result.inventory(),
                    (context, batchResult) -> {
                        symbolPersistingConsumer.accept(context, batchResult);
                        for (BatchFileResult fileResult : batchResult.results()) {
                            if (fileResult.extractedReferences() != null) {
                                extractedReferences.add(fileResult.extractedReferences());
                            }
                        }
                    });
            ResolutionOutcome resolutionOutcome = referenceResolutionService.resolveAndPersist(
                    result.repositoryId(),
                    result.repositoryVersionId(),
                    extractedReferences);
            LOG.info("[Phase 2E.3 Complete] jobId={} versionId={} indexable={} javaFiles={} parsed={} "
                            + "refs={} resolved={} edges={}",
                    job.id(), result.repositoryVersionId(), result.inventory().indexableCount(),
                    astSummary.eligibleJavaFiles(), astSummary.parsedCleanCount(),
                    resolutionOutcome.summary().totalReferences(),
                    resolutionOutcome.summary().resolvedCount(),
                    resolutionOutcome.persistenceResult().edgesPersisted());
            return result;
        }
    }
}
