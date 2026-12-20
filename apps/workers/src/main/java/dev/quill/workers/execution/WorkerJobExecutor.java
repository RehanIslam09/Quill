package dev.quill.workers.execution;

import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Claims and executes durable analysis jobs with lease heartbeats and exponential retry backoff.
 */
@Component
public class WorkerJobExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(WorkerJobExecutor.class);

    private final WorkerJobRepository jobRepository;
    private final AnalyzePrPlaceholderHandler placeholderHandler;
    private final MeterRegistry meterRegistry;
    private final String workerId;
    private final Duration leaseDuration;

    public WorkerJobExecutor(
            WorkerJobRepository jobRepository,
            AnalyzePrPlaceholderHandler placeholderHandler,
            MeterRegistry meterRegistry,
            @Value("${quill.jobs.lease-duration-seconds:300}") long leaseDurationSeconds) {
        this.jobRepository = Objects.requireNonNull(jobRepository, "jobRepository must not be null");
        this.placeholderHandler = Objects.requireNonNull(placeholderHandler, "placeholderHandler must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
        this.workerId = "worker-" + UUID.randomUUID();
        this.leaseDuration = Duration.ofSeconds(Math.max(5L, leaseDurationSeconds));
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

        ScheduledExecutorService heartbeatPool = Executors.newSingleThreadScheduledExecutor();
        long heartbeatIntervalSeconds = Math.max(1L, leaseDuration.toSeconds() / 3L);
        heartbeatPool.scheduleAtFixedRate(
                () -> jobRepository.renewLease(job.id(), workerId, leaseDuration),
                heartbeatIntervalSeconds,
                heartbeatIntervalSeconds,
                TimeUnit.SECONDS);

        try {
            dispatchJob(job);
            boolean completed = jobRepository.markCompleted(job.id(), workerId);
            if (completed) {
                meterRegistry.counter("quill.job.completed", "jobType", job.jobType()).increment();
                LOG.info("Completed jobId={} jobType={} workerId={}", job.id(), job.jobType(), workerId);
            } else {
                LOG.warn("Job ownership lost before completion for jobId={} workerId={}", job.id(), workerId);
            }
        } catch (RepositoryIngestionException ex) {
            if (!ex.isRetryable()) {
                jobRepository.recordPermanentFailure(job.id(), workerId, ex.getMessage());
                meterRegistry.counter("quill.job.failed", "jobType", job.jobType()).increment();
                LOG.error("Job permanently failed (non-retryable {}) jobId={}", ex.getFailureKind(), job.id(), ex);
            } else {
                handleRetryableFailure(job, ex);
            }
        } catch (Exception ex) {
            handleRetryableFailure(job, ex);
        } finally {
            heartbeatPool.shutdownNow();
        }
        return true;
    }

    private void handleRetryableFailure(ClaimedWorkerJob job, Exception ex) {
        Duration backoff = Duration.ofSeconds(5L * (1L << Math.min(job.attemptCount(), 5)));
        boolean terminal = jobRepository.recordFailure(job.id(), workerId, ex.getMessage(), backoff);
        if (terminal) {
            meterRegistry.counter("quill.job.failed", "jobType", job.jobType()).increment();
            LOG.error("Job permanently failed after {} attempts jobId={}", job.attemptCount(), job.id(), ex);
        } else {
            meterRegistry.counter("quill.job.retried", "jobType", job.jobType()).increment();
            LOG.warn("Job failed; scheduled retry in {}s jobId={} attempt={}",
                    backoff.toSeconds(), job.id(), job.attemptCount(), ex);
        }
    }

    public int drainAvailableJobs() {
        int processed = 0;
        while (processNextAvailableJob()) {
            processed++;
        }
        return processed;
    }

    private void dispatchJob(ClaimedWorkerJob job) {
        if ("ANALYZE_PR".equals(job.jobType())) {
            placeholderHandler.execute(job);
            return;
        }
        throw new UnsupportedOperationException("Unsupported jobType in Phase 1E: " + job.jobType());
    }
}
