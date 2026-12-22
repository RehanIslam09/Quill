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
import dev.quill.engine.indexer.workspace.RepositoryWorkspaceManager;
import dev.quill.workers.ingestion.RemoteUrlResolver;
import dev.quill.workers.ingestion.RepositoryIngestionService;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.ReindexMode;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionOutcome;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionResult;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerJobRepository.RepositoryIndexContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class IndexRepositoryHandlerTest {

    @Test
    void shouldRejectInvalidOrInconsistentRepositoryIndexJobBeforeWorkspaceAccess() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        RepositoryWorkspaceManager workspaceManager = mock(RepositoryWorkspaceManager.class);
        RemoteUrlResolver urlResolver = mock(RemoteUrlResolver.class);
        var ingestionService = new RepositoryIngestionService(
                jobRepository, workspaceManager, urlResolver, new SimpleMeterRegistry());

        UUID jobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();

        // Missing or non-hex target SHA
        ClaimedWorkerJob badShaJob = new ClaimedWorkerJob(
                jobId, repoId, "INDEX_REPOSITORY", "not-a-sha", null, 1, 3, false);
        assertThatThrownBy(() -> ingestionService.requireValidRepositoryIndexContext(badShaJob))
                .isInstanceOf(PermanentJobFailureException.class)
                .hasMessageContaining("target_sha");

        // Missing linked repository_version_id
        String validSha = "a".repeat(40);
        ClaimedWorkerJob validShaJob = new ClaimedWorkerJob(
                jobId, repoId, "INDEX_REPOSITORY", validSha, null, 1, 3, false);
        when(jobRepository.loadRepositoryIndexContext(jobId))
                .thenReturn(Optional.of(new RepositoryIndexContext(repoId, "acme/app", "main", null, null)));
        assertThatThrownBy(() -> ingestionService.requireValidRepositoryIndexContext(validShaJob))
                .isInstanceOf(PermanentJobFailureException.class)
                .hasMessageContaining("repository_version_id");

        // SHA mismatch between job.target_sha and repository_versions.commit_sha
        when(jobRepository.loadRepositoryIndexContext(jobId))
                .thenReturn(Optional.of(new RepositoryIndexContext(
                        repoId, "acme/app", "main", versionId, "b".repeat(40))));
        assertThatThrownBy(() -> ingestionService.requireValidRepositoryIndexContext(validShaJob))
                .isInstanceOf(PermanentJobFailureException.class)
                .hasMessageContaining("mismatch");

        verify(workspaceManager, never()).acquireWorkspace(any(), any());
    }

    @Test
    void shouldMarkIndexingBeforeWorkspaceAcquisitionAndCloseLeaseAfterOrchestration() {
        RepositoryIngestionService ingestionService = mock(RepositoryIngestionService.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        RepositoryIndexingOrchestrator orchestrator = mock(RepositoryIndexingOrchestrator.class);
        PrWorkspaceLease lease = mock(PrWorkspaceLease.class);

        UUID jobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String targetSha = "c".repeat(40);
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, repoId, "INDEX_REPOSITORY", targetSha, null, 1, 3, false, "worker-1");
        var context = new RepositoryIndexContext(repoId, "acme/app", "main", versionId, targetSha);
        var token = new BatchCancellationToken();
        var acquisition = new VersionAcquisitionResult(
                versionId, "PENDING", "INDEXING", VersionAcquisitionOutcome.ACQUIRED_FOR_INDEXING, jobId);

        when(ingestionService.requireValidRepositoryIndexContext(job)).thenReturn(context);
        when(fileInventoryRepository.acquireExistingVersionForIndexing(
                versionId, job.toFencingContext(), ReindexMode.NORMAL_REUSE))
                .thenReturn(acquisition);
        when(ingestionService.acquireForRepositoryIndexJob(job, context)).thenReturn(lease);

        var handler = new IndexRepositoryHandler(ingestionService, fileInventoryRepository, orchestrator);
        assertThat(handler.supportedJobType()).isEqualTo("INDEX_REPOSITORY");

        handler.execute(job, token);

        InOrder order = inOrder(ingestionService, fileInventoryRepository, orchestrator, lease);
        order.verify(ingestionService).requireValidRepositoryIndexContext(job);
        order.verify(fileInventoryRepository).acquireExistingVersionForIndexing(
                versionId, job.toFencingContext(), ReindexMode.NORMAL_REUSE);
        order.verify(ingestionService).acquireForRepositoryIndexJob(job, context);
        order.verify(orchestrator).indexWorkspace(job, lease, token);
        order.verify(lease).close();
    }

    @Test
    void shouldSkipWorkspaceAcquisitionAndOrchestrationWhenVersionIsReused() {
        RepositoryIngestionService ingestionService = mock(RepositoryIngestionService.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        RepositoryIndexingOrchestrator orchestrator = mock(RepositoryIndexingOrchestrator.class);

        UUID jobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String targetSha = "c".repeat(40);
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, repoId, "INDEX_REPOSITORY", targetSha, null, 1, 3, false, "worker-1");
        var context = new RepositoryIndexContext(repoId, "acme/app", "main", versionId, targetSha);
        var acquisition = new VersionAcquisitionResult(
                versionId, "READY", "READY", VersionAcquisitionOutcome.REUSED_READY, null);

        when(ingestionService.requireValidRepositoryIndexContext(job)).thenReturn(context);
        when(fileInventoryRepository.acquireExistingVersionForIndexing(
                versionId, job.toFencingContext(), ReindexMode.NORMAL_REUSE))
                .thenReturn(acquisition);

        var handler = new IndexRepositoryHandler(ingestionService, fileInventoryRepository, orchestrator);
        handler.execute(job, new BatchCancellationToken());

        verify(ingestionService, never()).acquireForRepositoryIndexJob(any(), any());
        verify(orchestrator, never()).indexWorkspace(any(), any(), any());
    }

    @Test
    void shouldThrowConcurrentVersionIndexingExceptionWhenAnotherWorkerHoldsLock() {
        RepositoryIngestionService ingestionService = mock(RepositoryIngestionService.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        RepositoryIndexingOrchestrator orchestrator = mock(RepositoryIndexingOrchestrator.class);

        UUID jobId = UUID.randomUUID();
        UUID activeOwnerJobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String targetSha = "c".repeat(40);
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, repoId, "INDEX_REPOSITORY", targetSha, null, 1, 3, false, "worker-2");
        var context = new RepositoryIndexContext(repoId, "acme/app", "main", versionId, targetSha);
        var acquisition = new VersionAcquisitionResult(
                versionId,
                "INDEXING",
                "INDEXING",
                VersionAcquisitionOutcome.CONCURRENT_INDEXING_IN_PROGRESS,
                activeOwnerJobId);

        when(ingestionService.requireValidRepositoryIndexContext(job)).thenReturn(context);
        when(fileInventoryRepository.acquireExistingVersionForIndexing(
                versionId, job.toFencingContext(), ReindexMode.NORMAL_REUSE))
                .thenReturn(acquisition);

        var handler = new IndexRepositoryHandler(ingestionService, fileInventoryRepository, orchestrator);
        assertThatThrownBy(() -> handler.execute(job, new BatchCancellationToken()))
                .isInstanceOf(ConcurrentVersionIndexingException.class)
                .satisfies(ex -> {
                    ConcurrentVersionIndexingException ce = (ConcurrentVersionIndexingException) ex;
                    assertThat(ce.getRepositoryVersionId()).isEqualTo(versionId);
                    assertThat(ce.getActiveOwnerJobId()).isEqualTo(activeOwnerJobId);
                });

        verify(ingestionService, never()).acquireForRepositoryIndexJob(any(), any());
        verify(orchestrator, never()).indexWorkspace(any(), any(), any());
    }
}
