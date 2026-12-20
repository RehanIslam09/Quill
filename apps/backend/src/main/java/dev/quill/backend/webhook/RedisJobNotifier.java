package dev.quill.backend.webhook;

import dev.quill.backend.persistence.jdbc.AnalysisJobJdbcRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Publishes durable job IDs to Redis after the PostgreSQL transaction commits.
 * Redis failures never roll back database state; missed notifications are recovered by the worker sweeper.
 */
@Component
public class RedisJobNotifier {

    private static final Logger LOG = LoggerFactory.getLogger(RedisJobNotifier.class);

    private final StringRedisTemplate redisTemplate;
    private final AnalysisJobJdbcRepository jobJdbcRepository;
    private final MeterRegistry meterRegistry;
    private final String queueKey;

    public RedisJobNotifier(
            StringRedisTemplate redisTemplate,
            AnalysisJobJdbcRepository jobJdbcRepository,
            MeterRegistry meterRegistry,
            @Value("${quill.jobs.redis-queue-key:quill:jobs:notify}") String queueKey) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.jobJdbcRepository = Objects.requireNonNull(jobJdbcRepository, "jobJdbcRepository must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
        this.queueKey = Objects.requireNonNull(queueKey, "queueKey must not be null");
    }

    public void notifyAfterCommit(UUID jobId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishNotification(jobId);
                }
            });
        } else {
            publishNotification(jobId);
        }
    }

    public void publishNotification(UUID jobId) {
        try {
            redisTemplate.opsForList().leftPush(queueKey, jobId.toString());
            jobJdbcRepository.markEnqueued(jobId);
            LOG.info("Published job notification to Redis queueKey={} jobId={}", queueKey, jobId);
        } catch (Exception ex) {
            meterRegistry.counter("quill.job.redis_notify_failed").increment();
            LOG.warn("Redis notification failed for jobId={}; DB sweeper will recover", jobId, ex);
        }
    }
}
