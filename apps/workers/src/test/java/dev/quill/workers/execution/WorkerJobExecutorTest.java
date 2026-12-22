package dev.quill.workers.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;

class WorkerJobExecutorTest {

    @Test
    void shouldFailConstructionOnDuplicateJobTypeHandlers() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        WorkerJobHandler first = handlerFor("INDEX_REPOSITORY");
        WorkerJobHandler second = handlerFor("INDEX_REPOSITORY");

        assertThatThrownBy(() -> new WorkerJobExecutor(
                jobRepository,
                fileInventoryRepository,
                List.of(first, second),
                new SimpleMeterRegistry(),
                Duration.ofSeconds(30),
                Duration.ofSeconds(10)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INDEX_REPOSITORY");
    }

    @Test
    void shouldDispatchIndexRepositoryAndAnalyzePrHandlersAndComplete() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        WorkerJobHandler indexHandler = handlerFor("INDEX_REPOSITORY");
        WorkerJobHandler analyzePrHandler = handlerFor("ANALYZE_PR");

        UUID indexJobId = UUID.randomUUID();
        UUID prJobId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        ClaimedWorkerJob indexJob = new ClaimedWorkerJob(
                indexJobId, repoId, "INDEX_REPOSITORY", "a".repeat(40), null, 1, 3, false);
        ClaimedWorkerJob prJob = new ClaimedWorkerJob(
                prJobId, repoId, "ANALYZE_PR", "b".repeat(40), UUID.randomUUID(), 1, 3, false);

        when(jobRepository.claimNextJob(anyString(), any())).thenReturn(Optional.of(indexJob), Optional.of(prJob));
        when(jobRepository.markCompleted(eq(indexJobId), anyString())).thenReturn(true);
        when(jobRepository.markCompleted(eq(prJobId), anyString())).thenReturn(true);

        var executor = new WorkerJobExecutor(
                jobRepository,
                fileInventoryRepository,
                List.of(indexHandler, analyzePrHandler),
                new SimpleMeterRegistry(),
                Duration.ofSeconds(30),
                Duration.ofSeconds(10));

        assertThat(executor.processNextAvailableJob()).isTrue();
        assertThat(executor.processNextAvailableJob()).isTrue();

        verify(indexHandler).execute(eq(indexJob), any(BatchCancellationToken.class));
        verify(analyzePrHandler).execute(eq(prJob), any(BatchCancellationToken.class));
        verify(fileInventoryRepository, never()).markVersionFailed(any());
    }

    @Test
    void shouldFailPermanentlyAndMarkLinkedVersionFailedOnUnsupportedJobType() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        UUID jobId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        ClaimedWorkerJob unknownJob = new ClaimedWorkerJob(
                jobId, UUID.randomUUID(), "UNKNOWN_TYPE", "a".repeat(40), null, 1, 3, false);

        when(jobRepository.claimNextJob(anyString(), any())).thenReturn(Optional.of(unknownJob));
        when(jobRepository.recordPermanentFailure(eq(jobId), anyString(), anyString())).thenReturn(true);
        when(jobRepository.findJobRepositoryVersionId(jobId)).thenReturn(Optional.of(versionId));

        var executor = new WorkerJobExecutor(
                jobRepository,
                fileInventoryRepository,
                List.of(handlerFor("INDEX_REPOSITORY")),
                new SimpleMeterRegistry(),
                Duration.ofSeconds(30),
                Duration.ofSeconds(10));

        assertThat(executor.processNextAvailableJob()).isTrue();
        verify(jobRepository).recordPermanentFailure(eq(jobId), anyString(), anyString());
        verify(jobRepository, never()).recordFailure(any(), any(), any(), any());
        verify(fileInventoryRepository).markVersionFailedForTerminalJob(
                eq(versionId), eq(jobId), anyString(), eq(1));
    }

    @Test
    void shouldOnlyMarkLinkedVersionFailedWhenRetryableFailureExhaustsAttempts() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        WorkerJobHandler indexHandler = handlerFor("INDEX_REPOSITORY");
        UUID jobId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, UUID.randomUUID(), "INDEX_REPOSITORY", "a".repeat(40), null, 1, 3, false);

        when(jobRepository.claimNextJob(anyString(), any())).thenReturn(Optional.of(job));
        doThrow(new RepositoryIngestionException(FailureKind.TRANSIENT_NETWORK_ERROR, "network blip"))
                .when(indexHandler).execute(any(), any());
        when(jobRepository.findJobRepositoryVersionId(jobId)).thenReturn(Optional.of(versionId));

        // Attempt 1: non-terminal retry -> version must NOT be marked FAILED yet
        when(jobRepository.recordFailure(eq(jobId), anyString(), anyString(), any())).thenReturn(false);

        var executor = new WorkerJobExecutor(
                jobRepository,
                fileInventoryRepository,
                List.of(indexHandler),
                new SimpleMeterRegistry(),
                Duration.ofSeconds(30),
                Duration.ofSeconds(10));

        executor.processNextAvailableJob();
        verify(fileInventoryRepository, never()).markVersionFailedForTerminalJob(
                any(), any(), any(), anyInt());

        // Attempt 3: terminal failure -> version transitions to FAILED
        when(jobRepository.recordFailure(eq(jobId), anyString(), anyString(), any())).thenReturn(true);
        executor.processNextAvailableJob();
        verify(fileInventoryRepository).markVersionFailedForTerminalJob(
                eq(versionId), eq(jobId), anyString(), eq(1));
    }

    @Test
    void shouldDeferConcurrentJobWithoutConsumingAttemptOrFailingVersion() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        WorkerJobHandler indexHandler = handlerFor("INDEX_REPOSITORY");
        UUID jobId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID activeOwnerJobId = UUID.randomUUID();
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, UUID.randomUUID(), "INDEX_REPOSITORY", "a".repeat(40), null, 1, 3, false);

        when(jobRepository.claimNextJob(anyString(), any())).thenReturn(Optional.of(job));
        when(jobRepository.deferConcurrentJob(eq(jobId), anyString(), any())).thenReturn(true);
        doThrow(new ConcurrentVersionIndexingException(versionId, activeOwnerJobId, "active owner"))
                .when(indexHandler).execute(any(), any());

        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        var controlledBackoff = new ConcurrentDeferralBackoffStrategy(
                Duration.ofMillis(1000), Duration.ofMillis(4000), Duration.ofMillis(10000), () -> 0.5d);
        var executor = new WorkerJobExecutor(
                jobRepository,
                fileInventoryRepository,
                List.of(indexHandler),
                meters,
                controlledBackoff,
                Duration.ofSeconds(30),
                Duration.ofSeconds(10));

        assertThat(executor.processNextAvailableJob()).isTrue();
        // upper = 4000ms, random = 0.5 -> factor = 0.75 -> 3000ms
        verify(jobRepository).deferConcurrentJob(eq(jobId), anyString(), eq(Duration.ofMillis(3000)));
        verify(jobRepository, never()).markCompleted(any(), any());
        verify(jobRepository, never()).recordFailure(any(), any(), any(), any());
        verify(jobRepository, never()).recordPermanentFailure(any(), any(), any());
        verify(fileInventoryRepository, never()).markVersionFailedForTerminalJob(
                any(), any(), any(), anyInt());
        assertThat(meters.counter("quill.job.deferred_concurrent", "jobType", "INDEX_REPOSITORY").count())
                .isEqualTo(1.0d);
    }

    @Test
    void shouldKeepRunningHeartbeatAfterTransientDatabaseException() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        WorkerJobHandler indexHandler = handlerFor("INDEX_REPOSITORY");
        UUID jobId = UUID.randomUUID();
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, UUID.randomUUID(), "INDEX_REPOSITORY", "a".repeat(40), null, 1, 3, false);

        AtomicInteger heartbeatCalls = new AtomicInteger();
        when(jobRepository.claimNextJob(anyString(), any())).thenReturn(Optional.of(job));
        when(jobRepository.renewLease(eq(jobId), anyString(), any())).thenAnswer(inv -> {
            int call = heartbeatCalls.incrementAndGet();
            if (call == 1) {
                throw new TransientDataAccessResourceException("temporary postgres restart");
            }
            return true;
        });
        when(jobRepository.markCompleted(eq(jobId), anyString())).thenReturn(true);
        doAnswer(inv -> {
            long deadline = System.currentTimeMillis() + 2_000L;
            while (heartbeatCalls.get() < 3 && System.currentTimeMillis() < deadline) {
                Thread.sleep(15L);
            }
            return null;
        }).when(indexHandler).execute(any(), any());

        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        var executor = new WorkerJobExecutor(
                jobRepository,
                fileInventoryRepository,
                List.of(indexHandler),
                meters,
                Duration.ofSeconds(30),
                Duration.ofMillis(20));

        assertThat(executor.processNextAvailableJob()).isTrue();
        assertThat(heartbeatCalls.get()).isGreaterThanOrEqualTo(3);
        assertThat(meters.counter("quill.job.heartbeat_errors", "jobType", "INDEX_REPOSITORY").count())
                .isEqualTo(1.0d);
        verify(jobRepository).markCompleted(eq(jobId), anyString());
    }

    @Test
    void shouldCancelExecutionAndNeverTouchCompletionOrVersionWhenLeaseLost() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        WorkerFileInventoryRepository fileInventoryRepository = mock(WorkerFileInventoryRepository.class);
        WorkerJobHandler indexHandler = handlerFor("INDEX_REPOSITORY");
        UUID jobId = UUID.randomUUID();
        ClaimedWorkerJob job = new ClaimedWorkerJob(
                jobId, UUID.randomUUID(), "INDEX_REPOSITORY", "a".repeat(40), null, 1, 3, false);

        when(jobRepository.claimNextJob(anyString(), any())).thenReturn(Optional.of(job));
        when(jobRepository.renewLease(eq(jobId), anyString(), any())).thenReturn(false);

        AtomicBoolean sawCancelled = new AtomicBoolean(false);
        doAnswer(inv -> {
            BatchCancellationToken token = inv.getArgument(1);
            long deadline = System.currentTimeMillis() + 2_000L;
            while (!token.isCancelled() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            sawCancelled.set(token.isCancelled());
            throw new JobOwnershipLostException("Aborted after lease loss");
        }).when(indexHandler).execute(any(), any());

        var executor = new WorkerJobExecutor(
                jobRepository,
                fileInventoryRepository,
                List.of(indexHandler),
                new SimpleMeterRegistry(),
                Duration.ofSeconds(30),
                Duration.ofMillis(15));

        assertThat(executor.processNextAvailableJob()).isTrue();
        assertThat(sawCancelled).isTrue();
        verify(jobRepository, never()).markCompleted(any(), any());
        verify(jobRepository, never()).recordFailure(any(), any(), any(), any());
        verify(jobRepository, never()).recordPermanentFailure(any(), any(), any());
        verify(fileInventoryRepository, never()).markVersionFailedForTerminalJob(
                any(), any(), any(), anyInt());
        verify(jobRepository, atLeast(1)).renewLease(eq(jobId), anyString(), any());
    }

    private static WorkerJobHandler handlerFor(String jobType) {
        WorkerJobHandler handler = mock(WorkerJobHandler.class);
        when(handler.supportedJobType()).thenReturn(jobType);
        return handler;
    }
}
