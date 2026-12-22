package dev.quill.workers.execution;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Claims and executes durable analysis jobs with extensible handler dispatch,
 * resilient lease heartbeats, cooperative cancellation on lease loss, and exponential retry backoff.
 */
@Component
public class WorkerJobExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(WorkerJobExecutor.class);

    private final WorkerJobRepository jobRepository;
    private final WorkerFileInventoryRepository fileInventoryRepository;
    private final Map<String, WorkerJobHandler> handlersByType;
    private final MeterRegistry meterRegistry;
    private final ConcurrentDeferralBackoffStrategy deferralBackoffStrategy;
    private final String workerId;
    private final Duration leaseDuration;
    private final Duration heartbeatInterval;

    @Autowired
    public WorkerJobExecutor(
            WorkerJobRepository jobRepository,
            WorkerFileInventoryRepository fileInventoryRepository,
            List<WorkerJobHandler> handlers,
            MeterRegistry meterRegistry,
            ConcurrentDeferralBackoffStrategy deferralBackoffStrategy,
            @Value("${quill.jobs.lease-duration-seconds:300}") long leaseDurationSeconds) {
        this(
                jobRepository,
                fileInventoryRepository,
                handlers,
                meterRegistry,
                deferralBackoffStrategy,
                Duration.ofSeconds(Math.max(5L, leaseDurationSeconds)),
                Duration.ofSeconds(Math.max(1L, Math.max(5L, leaseDurationSeconds) / 3L)));
    }

    WorkerJobExecutor(
            WorkerJobRepository jobRepository,
            WorkerFileInventoryRepository fileInventoryRepository,
            List<WorkerJobHandler> handlers,
            MeterRegistry meterRegistry,
            Duration leaseDuration,
            Duration heartbeatInterval) {
        this(
                jobRepository,
                fileInventoryRepository,
                handlers,
                meterRegistry,
                new ConcurrentDeferralBackoffStrategy(1000L, 2000L, 30000L),
                leaseDuration,
                heartbeatInterval);
    }

    WorkerJobExecutor(
            WorkerJobRepository jobRepository,
            WorkerFileInventoryRepository fileInventoryRepository,
            List<WorkerJobHandler> handlers,
            MeterRegistry meterRegistry,
            ConcurrentDeferralBackoffStrategy deferralBackoffStrategy,
            Duration leaseDuration,
            Duration heartbeatInterval) {
        this.jobRepository = Objects.requireNonNull(jobRepository, "jobRepository must not be null");
        this.fileInventoryRepository = Objects.requireNonNull(
                fileInventoryRepository, "fileInventoryRepository must not be null");
        Objects.requireNonNull(handlers, "handlers must not be null");
        Map<String, WorkerJobHandler> handlerMap = new HashMap<>();
        for (WorkerJobHandler handler : handlers) {
            Objects.requireNonNull(handler, "handler must not be null");
            String jobType = Objects.requireNonNull(
                    handler.supportedJobType(), "supportedJobType must not be null");
            WorkerJobHandler existing = handlerMap.putIfAbsent(jobType, handler);
            if (existing != null) {
                throw new IllegalStateException("Duplicate WorkerJobHandler for jobType=" + jobType);
            }
        }
        this.handlersByType = Map.copyOf(handlerMap);
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
        this.deferralBackoffStrategy = Objects.requireNonNull(
                deferralBackoffStrategy, "deferralBackoffStrategy must not be null");
        this.workerId = "worker-" + UUID.randomUUID();
        this.leaseDuration = Objects.requireNonNull(leaseDuration, "leaseDuration must not be null");
        this.heartbeatInterval = Objects.requireNonNull(heartbeatInterval, "heartbeatInterval must not be null");
    }

    public boolean processNextAvailableJob() {
        Optional<ClaimedWorkerJob> claimedOpt = jobRepository.claimNextJob(workerId, leaseDuration);
        if (claimedOpt.isEmpty()) {
            return false;
        }
        ClaimedWorkerJob job = claimedOpt.get();
        meterRegistry.counter("quill.job.claimed", "jobType", job.jobType()).increment();
        if (job.recoveredLease()) {
            meterRegistry.counter("quill.job.lease_recovered", "jobType", job.jobType()).increment();
            LOG.warn("Recovered expired lease for jobId={} attempt={} workerId={}",
                    job.id(), job.attemptCount(), workerId);
        } else {
            LOG.info("Claimed jobId={} jobType={} attempt={} workerId={}",
                    job.id(), job.jobType(), job.attemptCount(), workerId);
        }

        BatchCancellationToken cancellationToken = new BatchCancellationToken();
        AtomicBoolean ownershipLost = new AtomicBoolean(false);
        ScheduledExecutorService heartbeatPool = Executors.newSingleThreadScheduledExecutor();
        long heartbeatDelayMs = Math.max(10L, heartbeatInterval.toMillis());
        heartbeatPool.scheduleAtFixedRate(
                () -> runHeartbeat(job, cancellationToken, ownershipLost),
                heartbeatDelayMs,
                heartbeatDelayMs,
                TimeUnit.MILLISECONDS);

        try {
            dispatchJob(job, cancellationToken);
            if (ownershipLost.get() || cancellationToken.isCancelled()) {
                deferralBackoffStrategy.reset(job.id());
                LOG.warn("Skipping job completion after cancellation or lease loss jobId={} workerId={}",
                        job.id(), workerId);
            } else {
                boolean completed = jobRepository.markCompleted(job.id(), workerId);
                deferralBackoffStrategy.reset(job.id());
                if (completed) {
                    meterRegistry.counter("quill.job.completed", "jobType", job.jobType()).increment();
                    LOG.info("Completed jobId={} jobType={} workerId={}", job.id(), job.jobType(), workerId);
                } else {
                    ownershipLost.set(true);
                    meterRegistry.counter("quill.job.lease_lost", "jobType", job.jobType()).increment();
                    LOG.warn("Job ownership lost before completion for jobId={} workerId={}",
                            job.id(), workerId);
                }
            }
        } catch (ConcurrentVersionIndexingException ex) {
            handleConcurrentDeferral(job, ex, ownershipLost);
        } catch (JobOwnershipLostException ex) {
            deferralBackoffStrategy.reset(job.id());
            if (ownershipLost.get()) {
                LOG.warn("Aborted job execution after losing lease ownership jobId={} workerId={}: {}",
                        job.id(), workerId, safeErrorMessage(ex));
            } else {
                handleRetryableFailure(job, ex, ownershipLost);
            }
        } catch (PermanentJobFailureException ex) {
            recordPermanentTerminalFailure(job, ex, ownershipLost);
        } catch (RepositoryIngestionException ex) {
            if (!ex.isRetryable()) {
                recordPermanentTerminalFailure(job, ex, ownershipLost);
            } else {
                handleRetryableFailure(job, ex, ownershipLost);
            }
        } catch (Exception ex) {
            handleRetryableFailure(job, ex, ownershipLost);
        } finally {
            heartbeatPool.shutdownNow();
        }
        return true;
    }

    public int drainAvailableJobs() {
        int processed = 0;
        while (processNextAvailableJob()) {
            processed++;
        }
        return processed;
    }

    private void runHeartbeat(
            ClaimedWorkerJob job,
            BatchCancellationToken cancellationToken,
            AtomicBoolean ownershipLost) {
        try {
            boolean renewed = jobRepository.renewLease(job.id(), workerId, leaseDuration);
            if (!renewed) {
                if (ownershipLost.compareAndSet(false, true)) {
                    meterRegistry.counter("quill.job.lease_lost", "jobType", job.jobType()).increment();
                    LOG.warn("Worker lost lease ownership during execution jobId={} workerId={}",
                            job.id(), workerId);
                }
                cancellationToken.cancel();
            }
        } catch (RuntimeException ex) {
            meterRegistry.counter("quill.job.heartbeat_errors", "jobType", job.jobType()).increment();
            LOG.warn("Transient lease heartbeat failure jobId={} workerId={} error={}",
                    job.id(), workerId, ex.getClass().getSimpleName());
        }
    }

    private void dispatchJob(ClaimedWorkerJob job, BatchCancellationToken cancellationToken) {
        WorkerJobHandler handler = handlersByType.get(job.jobType());
        if (handler == null) {
            throw new PermanentJobFailureException("Unsupported jobType: " + job.jobType());
        }
        handler.execute(job, cancellationToken);
    }

    private void handleConcurrentDeferral(
            ClaimedWorkerJob job,
            ConcurrentVersionIndexingException ex,
            AtomicBoolean ownershipLost) {
        if (ownershipLost.get()) {
            deferralBackoffStrategy.reset(job.id());
            LOG.warn("Ignored concurrent indexing deferral after losing lease ownership jobId={} workerId={}",
                    job.id(), workerId);
            return;
        }
        Duration delay = deferralBackoffStrategy.nextDelay(job.id());
        boolean deferred = jobRepository.deferConcurrentJob(job.id(), workerId, delay);
        if (deferred) {
            meterRegistry.counter("quill.job.deferred_concurrent", "jobType", job.jobType()).increment();
            LOG.info("Deferred jobId={} workerId={} delayMs={} while versionId={} is actively indexed by jobId={}",
                    job.id(), workerId, delay.toMillis(), ex.getRepositoryVersionId(), ex.getActiveOwnerJobId());
        } else {
            deferralBackoffStrategy.reset(job.id());
            ownershipLost.set(true);
            LOG.warn("Skipped concurrent deferral after losing ownership jobId={} workerId={}",
                    job.id(), workerId);
        }
    }

    private void recordPermanentTerminalFailure(
            ClaimedWorkerJob job,
            Exception ex,
            AtomicBoolean ownershipLost) {
        deferralBackoffStrategy.reset(job.id());
        if (ownershipLost.get()) {
            LOG.warn("Ignored permanent failure after losing lease ownership jobId={} workerId={}",
                    job.id(), workerId);
            return;
        }
        String message = safeErrorMessage(ex);
        boolean recorded = jobRepository.recordPermanentFailure(job.id(), workerId, message);
        if (recorded) {
            markLinkedRepositoryVersionFailed(job);
            meterRegistry.counter("quill.job.failed", "jobType", job.jobType()).increment();
            LOG.error("Job permanently failed (non-retryable) jobId={} workerId={}: {}",
                    job.id(), workerId, message, ex);
        } else {
            LOG.warn("Skipped permanent failure transition after losing ownership jobId={} workerId={}",
                    job.id(), workerId);
        }
    }

    private void handleRetryableFailure(
            ClaimedWorkerJob job,
            Exception ex,
            AtomicBoolean ownershipLost) {
        deferralBackoffStrategy.reset(job.id());
        if (ownershipLost.get()) {
            LOG.warn("Ignored retryable failure after losing lease ownership jobId={} workerId={}",
                    job.id(), workerId);
            return;
        }
        Duration backoff = Duration.ofSeconds(5L * (1L << Math.min(job.attemptCount(), 5)));
        String message = safeErrorMessage(ex);
        boolean terminal = jobRepository.recordFailure(job.id(), workerId, message, backoff);
        if (terminal) {
            markLinkedRepositoryVersionFailed(job);
            meterRegistry.counter("quill.job.failed", "jobType", job.jobType()).increment();
            LOG.error("Job permanently failed after {} attempts jobId={}", job.attemptCount(), job.id(), ex);
        } else {
            meterRegistry.counter("quill.job.retried", "jobType", job.jobType()).increment();
            LOG.warn("Job failed; scheduled retry in {}s jobId={} attempt={}",
                    backoff.toSeconds(), job.id(), job.attemptCount(), ex);
        }
    }

    private void markLinkedRepositoryVersionFailed(ClaimedWorkerJob job) {
        try {
            jobRepository.findJobRepositoryVersionId(job.id())
                    .ifPresent(versionId -> fileInventoryRepository.markVersionFailedForTerminalJob(
                            versionId, job.id(), workerId, job.attemptCount()));
        } catch (RuntimeException ex) {
            LOG.error("Failed to transition linked repository_versions row to FAILED for jobId={}", job.id(), ex);
        }
    }

    private static String safeErrorMessage(Throwable ex) {
        String msg = ex.getMessage();
        return (msg == null || msg.isBlank()) ? ex.getClass().getSimpleName() : msg;
    }
}
