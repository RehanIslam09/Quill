package dev.quill.workers.execution;

import dev.quill.workers.persistence.WorkerJobRepository;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Manages the worker Redis notification listener, fallback DB sweeper, and graceful shutdown lifecycle.
 */
@Component
public class WorkerLifecycleService implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(WorkerLifecycleService.class);

    private final StringRedisTemplate redisTemplate;
    private final WorkerJobRepository jobRepository;
    private final WorkerJobExecutor jobExecutor;
    private final String queueKey;
    private final long pollIntervalMs;
    private final long sweeperIntervalMs;
    private final boolean enabled;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread consumerThread;
    private ScheduledExecutorService sweeperScheduler;

    public WorkerLifecycleService(
            StringRedisTemplate redisTemplate,
            WorkerJobRepository jobRepository,
            WorkerJobExecutor jobExecutor,
            @Value("${quill.jobs.redis-queue-key:quill:jobs:notify}") String queueKey,
            @Value("${quill.jobs.poll-interval-ms:2000}") long pollIntervalMs,
            @Value("${quill.jobs.sweeper-interval-ms:15000}") long sweeperIntervalMs,
            @Value("${quill.jobs.enabled:true}") boolean enabled) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.jobRepository = Objects.requireNonNull(jobRepository, "jobRepository must not be null");
        this.jobExecutor = Objects.requireNonNull(jobExecutor, "jobExecutor must not be null");
        this.queueKey = Objects.requireNonNull(queueKey, "queueKey must not be null");
        this.pollIntervalMs = pollIntervalMs;
        this.sweeperIntervalMs = sweeperIntervalMs;
        this.enabled = enabled;
    }

    @Override
    public void start() {
        if (!enabled || !running.compareAndSet(false, true)) {
            return;
        }
        consumerThread = new Thread(this::runConsumerLoop, "quill-worker-consumer");
        consumerThread.start();

        sweeperScheduler = Executors.newSingleThreadScheduledExecutor();
        sweeperScheduler.scheduleWithFixedDelay(
                this::sweepUnenqueuedJobsSafe,
                sweeperIntervalMs,
                sweeperIntervalMs,
                TimeUnit.MILLISECONDS);
        LOG.info("Started Quill worker consumer and sweeper queueKey={}", queueKey);
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        LOG.info("Gracefully shutting down Quill worker consumer...");
        if (sweeperScheduler != null) {
            sweeperScheduler.shutdown();
        }
        if (consumerThread != null) {
            try {
                consumerThread.join(10_000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        if (sweeperScheduler != null) {
            try {
                sweeperScheduler.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        LOG.info("Quill worker consumer stopped cleanly.");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    public int sweepUnenqueuedJobs() {
        List<UUID> missing = jobRepository.findUnenqueuedPendingJobIds(Duration.ofSeconds(15), 20);
        int reEnqueued = 0;
        for (UUID jobId : missing) {
            try {
                redisTemplate.opsForList().leftPush(queueKey, jobId.toString());
                jobRepository.markEnqueued(jobId);
                reEnqueued++;
                LOG.info("Sweeper re-enqueued missed jobId={}", jobId);
            } catch (Exception ex) {
                LOG.warn("Sweeper failed to push jobId={} to Redis", jobId, ex);
            }
        }
        return reEnqueued;
    }

    private void sweepUnenqueuedJobsSafe() {
        if (!running.get()) {
            return;
        }
        try {
            sweepUnenqueuedJobs();
        } catch (Exception ex) {
            LOG.warn("Unenqueued job sweeper iteration failed", ex);
        }
    }

    private void runConsumerLoop() {
        while (running.get()) {
            try {
                String notification = redisTemplate.opsForList().rightPop(
                        queueKey, Duration.ofMillis(Math.min(pollIntervalMs, 1000L)));
                if (notification != null || running.get()) {
                    jobExecutor.drainAvailableJobs();
                }
            } catch (Exception ex) {
                if (running.get()) {
                    LOG.warn("Redis poll failed; falling back to DB job claim", ex);
                    try {
                        jobExecutor.drainAvailableJobs();
                        Thread.sleep(pollIntervalMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
    }
}
