package dev.quill.workers.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.workers.diff.PullRequestDiffService;
import dev.quill.workers.discovery.FileDiscoveryResult;
import dev.quill.workers.ingestion.RepositoryIngestionService;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import dev.quill.workers.persistence.WorkerChangeSetPersistenceRepository.PersistedChangeSetResult;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.ReindexMode;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionOutcome;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionResult;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerJobRepository.PrIngestionContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class AnalyzePrHandlerTest {

    @Test
    void shouldReuseReadyVersionAndExistingChangeSetWithoutCloningWorkspace() {
        RepositoryIngestionService ingestionService = mock(RepositoryIngestionService.class);
        WorkerFileInventoryRepository inventoryRepository = mock(WorkerFileInventoryRepository.class);
        RepositoryIndexingOrchestrator orchestrator = mock(RepositoryIndexingOrchestrator.class);
        PullRequestDiffService diffService = mock(PullRequestDiffService.class);

        UUID jobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID revId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String headSha = "a".repeat(40);
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, repoId, "ANALYZE_PR", headSha, revId, 1, 3, false, "worker-1");
        PrIngestionContext ctx = new PrIngestionContext(
                repoId, "acme/repo", UUID.randomUUID(), revId, "b".repeat(40), headSha);

        when(ingestionService.requireValidPullRequestContext(job)).thenReturn(ctx);
        when(inventoryRepository.acquireOrReuseVersionForIndexing(
                repoId, headSha, job.toFencingContext(), ReindexMode.NORMAL_REUSE))
                .thenReturn(new VersionAcquisitionResult(
                        versionId, "READY", "READY", VersionAcquisitionOutcome.REUSED_READY, null));
        when(diffService.hasReusableChangeSet(revId)).thenReturn(true);

        var handler = new AnalyzePrPlaceholderHandler(
                ingestionService, inventoryRepository, orchestrator, diffService);
        FileDiscoveryResult result = handler.execute(job);

        assertThat(result.reused()).isTrue();
        assertThat(result.repositoryVersionId()).isEqualTo(versionId);
        assertThat(result.versionIndexStatus()).isEqualTo("READY");
        verify(ingestionService, never()).acquireForPullRequestContext(any());
        verify(orchestrator, never()).indexWorkspace(any(), any(), any());
        verify(diffService, never()).computeAndPersist(any(), any(), any(), any());
    }

    @Test
    void shouldComputeDiffOnlyWhenReadyVersionExistsButChangeSetMissing() {
        RepositoryIngestionService ingestionService = mock(RepositoryIngestionService.class);
        WorkerFileInventoryRepository inventoryRepository = mock(WorkerFileInventoryRepository.class);
        RepositoryIndexingOrchestrator orchestrator = mock(RepositoryIndexingOrchestrator.class);
        PullRequestDiffService diffService = mock(PullRequestDiffService.class);
        PrWorkspaceLease lease = mock(PrWorkspaceLease.class);

        UUID jobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID revId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String headSha = "a".repeat(40);
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, repoId, "ANALYZE_PR", headSha, revId, 1, 3, false, "worker-1");
        PrIngestionContext ctx = new PrIngestionContext(
                repoId, "acme/repo", UUID.randomUUID(), revId, "b".repeat(40), headSha);
        BatchCancellationToken token = new BatchCancellationToken();

        when(ingestionService.requireValidPullRequestContext(job)).thenReturn(ctx);
        when(inventoryRepository.acquireOrReuseVersionForIndexing(
                repoId, headSha, job.toFencingContext(), ReindexMode.NORMAL_REUSE))
                .thenReturn(new VersionAcquisitionResult(
                        versionId, "READY", "READY", VersionAcquisitionOutcome.REUSED_READY, null));
        when(diffService.hasReusableChangeSet(revId)).thenReturn(false);
        when(ingestionService.acquireForPullRequestContext(ctx)).thenReturn(lease);

        var handler = new AnalyzePrPlaceholderHandler(
                ingestionService, inventoryRepository, orchestrator, diffService);
        FileDiscoveryResult result = handler.execute(job);

        assertThat(result.reused()).isTrue();
        verify(orchestrator, never()).indexWorkspace(any(), any(), any());
        verify(diffService).computeAndPersist(any(), any(), any(), any());
        verify(lease).close();
        assertThat(token.isCancelled()).isFalse();
    }

    @Test
    void shouldDeferConcurrentIndexingBeforeCloningWorkspace() {
        RepositoryIngestionService ingestionService = mock(RepositoryIngestionService.class);
        WorkerFileInventoryRepository inventoryRepository = mock(WorkerFileInventoryRepository.class);
        RepositoryIndexingOrchestrator orchestrator = mock(RepositoryIndexingOrchestrator.class);
        PullRequestDiffService diffService = mock(PullRequestDiffService.class);

        UUID jobId = UUID.randomUUID();
        UUID activeOwnerJobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID revId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String headSha = "a".repeat(40);
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, repoId, "ANALYZE_PR", headSha, revId, 1, 3, false, "worker-2");
        PrIngestionContext ctx = new PrIngestionContext(
                repoId, "acme/repo", UUID.randomUUID(), revId, "b".repeat(40), headSha);

        when(ingestionService.requireValidPullRequestContext(job)).thenReturn(ctx);
        when(inventoryRepository.acquireOrReuseVersionForIndexing(
                repoId, headSha, job.toFencingContext(), ReindexMode.NORMAL_REUSE))
                .thenReturn(new VersionAcquisitionResult(
                        versionId,
                        "INDEXING",
                        "INDEXING",
                        VersionAcquisitionOutcome.CONCURRENT_INDEXING_IN_PROGRESS,
                        activeOwnerJobId));

        var handler = new AnalyzePrPlaceholderHandler(
                ingestionService, inventoryRepository, orchestrator, diffService);
        assertThatThrownBy(() -> handler.execute(job, new BatchCancellationToken()))
                .isInstanceOf(ConcurrentVersionIndexingException.class)
                .satisfies(ex -> {
                    var ce = (ConcurrentVersionIndexingException) ex;
                    assertThat(ce.getRepositoryVersionId()).isEqualTo(versionId);
                    assertThat(ce.getActiveOwnerJobId()).isEqualTo(activeOwnerJobId);
                });

        verify(ingestionService, never()).acquireForPullRequestContext(any());
        verify(orchestrator, never()).indexWorkspace(any(), any(), any());
        verify(diffService, never()).computeAndPersist(any(), any(), any(), any());
    }

    @Test
    void shouldAcquireVersionBeforeWorkspaceAndComputeDiffBeforeClosingLease() {
        RepositoryIngestionService ingestionService = mock(RepositoryIngestionService.class);
        WorkerFileInventoryRepository inventoryRepository = mock(WorkerFileInventoryRepository.class);
        RepositoryIndexingOrchestrator orchestrator = mock(RepositoryIndexingOrchestrator.class);
        PullRequestDiffService diffService = mock(PullRequestDiffService.class);
        PrWorkspaceLease lease = mock(PrWorkspaceLease.class);

        UUID jobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID revId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String headSha = "a".repeat(40);
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, repoId, "ANALYZE_PR", headSha, revId, 1, 3, false, "worker-1");
        PrIngestionContext ctx = new PrIngestionContext(
                repoId, "acme/repo", UUID.randomUUID(), revId, "b".repeat(40), headSha);
        BatchCancellationToken token = new BatchCancellationToken();

        when(ingestionService.requireValidPullRequestContext(job)).thenReturn(ctx);
        when(inventoryRepository.acquireOrReuseVersionForIndexing(
                repoId, headSha, job.toFencingContext(), ReindexMode.NORMAL_REUSE))
                .thenReturn(new VersionAcquisitionResult(
                        versionId,
                        "PENDING",
                        "INDEXING",
                        VersionAcquisitionOutcome.ACQUIRED_FOR_INDEXING,
                        jobId));
        when(diffService.hasReusableChangeSet(revId)).thenReturn(false);
        when(ingestionService.acquireForPullRequestContext(ctx)).thenReturn(lease);
        var discovery = new FileDiscoveryResult(repoId, versionId, headSha, null, false, "INDEXING");
        when(orchestrator.indexWorkspace(job, lease, token))
                .thenReturn(new RepositoryIndexingOrchestrator.IndexingOutcome(
                        discovery, null, null, "READY"));
        when(diffService.computeAndPersist(job, ctx, lease, token))
                .thenReturn(new PersistedChangeSetResult(
                        UUID.randomUUID(), "key", "COMPLETED", false, 1, 1, false, null, null));

        var handler = new AnalyzePrPlaceholderHandler(
                ingestionService, inventoryRepository, orchestrator, diffService);
        handler.execute(job, token);

        InOrder order = inOrder(ingestionService, inventoryRepository, orchestrator, diffService, lease);
        order.verify(ingestionService).requireValidPullRequestContext(job);
        order.verify(inventoryRepository).acquireOrReuseVersionForIndexing(
                repoId, headSha, job.toFencingContext(), ReindexMode.NORMAL_REUSE);
        order.verify(diffService).hasReusableChangeSet(revId);
        order.verify(ingestionService).acquireForPullRequestContext(ctx);
        order.verify(orchestrator).indexWorkspace(job, lease, token);
        order.verify(diffService).computeAndPersist(job, ctx, lease, token);
        order.verify(lease).close();
        assertThat(new SimpleMeterRegistry().getMeters()).isEmpty();
    }
}
