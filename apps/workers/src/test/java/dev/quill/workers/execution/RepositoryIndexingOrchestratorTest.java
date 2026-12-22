package dev.quill.workers.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.quill.engine.graph.resolution.ResolutionSummary;
import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.ExclusionReason;
import dev.quill.engine.indexer.discovery.FileCategory;
import dev.quill.engine.indexer.discovery.FileLanguage;
import dev.quill.engine.indexer.discovery.IndexabilityStatus;
import dev.quill.engine.indexer.discovery.RepositoryInventory;
import dev.quill.workers.ast.AstExtractionSummary;
import dev.quill.workers.ast.JavaAstExtractionService;
import dev.quill.workers.discovery.FileDiscoveryResult;
import dev.quill.workers.discovery.FileDiscoveryService;
import dev.quill.workers.execution.RepositoryIndexingOrchestrator.IndexingOutcome;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerReferencePersistenceRepository.PersistenceResult;
import dev.quill.workers.resolution.WorkerReferenceResolutionService;
import dev.quill.workers.resolution.WorkerReferenceResolutionService.ResolutionOutcome;
import dev.quill.workers.symbol.PersistingJavaAstChunkConsumer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RepositoryIndexingOrchestratorTest {

    @Test
    void shouldMarkReadyWhenNoAstOrDiscoveryFailuresOccurred() {
        Fixtures f = setupFixtures();
        AstExtractionSummary cleanAst = new AstExtractionSummary(
                1, 1, 1, 1, 0, 0, 0, 0, 1, 0, false, 15L, List.of());
        when(f.astExtractionService.extractWithReferences(any(), any(), any(), any(), any(), any()))
                .thenReturn(cleanAst);

        IndexingOutcome outcome = f.orchestrator.indexWorkspace(f.job, f.lease, f.token);

        assertThat(outcome.versionIndexStatus()).isEqualTo("READY");
        verify(f.fileInventoryRepository).markVersionReady(eq(f.versionId), any());
        verify(f.fileInventoryRepository, never()).markVersionPartial(any(), any());
        verify(f.referenceResolutionService).resolveAndPersist(eq(f.repoId), eq(f.versionId), any(), any());
    }

    @Test
    void shouldMarkPartialWhenAnyAstFileWasResourceLimitedOrFailed() {
        Fixtures f = setupFixtures();
        AstExtractionSummary partialAst = new AstExtractionSummary(
                2, 2, 2, 1, 0, 1, 0, 0, 1, 0, false, 20L, List.of());
        when(f.astExtractionService.extractWithReferences(any(), any(), any(), any(), any(), any()))
                .thenReturn(partialAst);

        IndexingOutcome outcome = f.orchestrator.indexWorkspace(f.job, f.lease, f.token);

        assertThat(outcome.versionIndexStatus()).isEqualTo("PARTIAL");
        verify(f.fileInventoryRepository).markVersionPartial(eq(f.versionId), any());
        verify(f.fileInventoryRepository, never()).markVersionReady(any(), any());
    }

    @Test
    void shouldThrowWhenAllSymbolPersistenceBatchesFail() {
        Fixtures f = setupFixtures();
        AstExtractionSummary allFailedConsumer = new AstExtractionSummary(
                1, 1, 1, 1, 0, 0, 0, 0, 2, 2, false, 20L, List.of());
        when(f.astExtractionService.extractWithReferences(any(), any(), any(), any(), any(), any()))
                .thenReturn(allFailedConsumer);

        assertThatThrownBy(() -> f.orchestrator.indexWorkspace(f.job, f.lease, f.token))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("All AST symbol persistence batches failed");

        verify(f.fileInventoryRepository, never()).markVersionReady(any(), any());
        verify(f.fileInventoryRepository, never()).markVersionPartial(any(), any());
        verify(f.referenceResolutionService, never()).resolveAndPersist(any(), any(), any(), any());
    }

    @Test
    void shouldAbortWithoutResolvingOrMarkingReadyWhenCancelledDuringExtraction() {
        Fixtures f = setupFixtures();
        when(f.astExtractionService.extractWithReferences(any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    f.token.cancel();
                    return new AstExtractionSummary(
                            2, 2, 1, 1, 0, 0, 0, 1, 1, 0, true, 12L, List.of());
                });

        assertThatThrownBy(() -> f.orchestrator.indexWorkspace(f.job, f.lease, f.token))
                .isInstanceOf(JobOwnershipLostException.class);

        verify(f.referenceResolutionService, never()).resolveAndPersist(any(), any(), any(), any());
        verify(f.fileInventoryRepository, never()).markVersionReady(any(), any());
        verify(f.fileInventoryRepository, never()).markVersionPartial(any(), any());
    }

    @Test
    void shouldSkipExtractionAndFinalizationWhenDiscoveryReusesExistingVersion() {
        Fixtures f = setupFixtures();
        String headSha = f.job.targetSha();
        var reusedInventory = new RepositoryInventory(f.repoId, headSha, List.of(), 0, 0, 0, 0L);
        var reusedDiscovery = new FileDiscoveryResult(f.repoId, f.versionId, headSha, reusedInventory, true, "READY");
        when(f.discoveryService.discoverAndPersist(f.job, f.lease)).thenReturn(reusedDiscovery);

        IndexingOutcome outcome = f.orchestrator.indexWorkspace(f.job, f.lease, f.token);

        assertThat(outcome.discoveryResult().reused()).isTrue();
        assertThat(outcome.versionIndexStatus()).isEqualTo("READY");
        assertThat(outcome.astSummary()).isNull();
        assertThat(outcome.resolutionOutcome()).isNull();
        verify(f.astExtractionService, never()).extractWithReferences(any(), any(), any(), any(), any(), any());
        verify(f.referenceResolutionService, never()).resolveAndPersist(any(), any(), any(), any());
        verify(f.fileInventoryRepository, never()).markVersionReady(any(), any());
        verify(f.fileInventoryRepository, never()).markVersionPartial(any(), any());
    }

    private Fixtures setupFixtures() {
        FileDiscoveryService discoveryService = mock(FileDiscoveryService.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        JavaAstExtractionService astExtractionService = mock(JavaAstExtractionService.class);
        PersistingJavaAstChunkConsumer chunkConsumer = mock(PersistingJavaAstChunkConsumer.class);
        WorkerReferenceResolutionService referenceResolutionService = mock(WorkerReferenceResolutionService.class);
        PrWorkspaceLease lease = mock(PrWorkspaceLease.class);

        UUID jobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String headSha = "d".repeat(40);
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, repoId, "INDEX_REPOSITORY", headSha, null, 1, 3, false, "worker-1");

        DiscoveredFile file = new DiscoveredFile(
                "src/App.java", "src/App.java", "java", FileLanguage.JAVA, FileCategory.SOURCE_CODE,
                50L, "hash", 3, false, false, false, false, ExclusionReason.NONE, IndexabilityStatus.INDEXABLE);
        var inventory = new RepositoryInventory(repoId, headSha, List.of(file), 1, 1, 0, 5L);
        var discoveryResult = new FileDiscoveryResult(repoId, versionId, headSha, inventory);

        when(discoveryService.discoverAndPersist(job, lease)).thenReturn(discoveryResult);
        when(referenceResolutionService.resolveAndPersist(eq(repoId), eq(versionId), any(), any()))
                .thenReturn(new ResolutionOutcome(
                        new ResolutionSummary(0, 0, 0, 0, 0, 0, Map.of(), Map.of()),
                        new PersistenceResult(0, 0, 0, 0)));

        var orchestrator = new RepositoryIndexingOrchestrator(
                discoveryService,
                fileInventoryRepository,
                astExtractionService,
                chunkConsumer,
                referenceResolutionService,
                new SimpleMeterRegistry());

        return new Fixtures(
                repoId,
                versionId,
                job,
                lease,
                new BatchCancellationToken(),
                discoveryService,
                fileInventoryRepository,
                astExtractionService,
                referenceResolutionService,
                orchestrator);
    }

    private record Fixtures(
            UUID repoId,
            UUID versionId,
            ClaimedWorkerJob job,
            PrWorkspaceLease lease,
            BatchCancellationToken token,
            FileDiscoveryService discoveryService,
            WorkerFileInventoryRepository fileInventoryRepository,
            JavaAstExtractionService astExtractionService,
            WorkerReferenceResolutionService referenceResolutionService,
            RepositoryIndexingOrchestrator orchestrator) {
    }
}
