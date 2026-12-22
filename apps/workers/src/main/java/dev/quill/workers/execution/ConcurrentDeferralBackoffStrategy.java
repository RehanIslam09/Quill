package dev.quill.workers.execution;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Computes bounded exponential backoff with equal jitter for concurrently deferred jobs,
 * avoiding synchronized thundering-herd retries and tight polling without consuming job attempts.
 */
@Component
public class ConcurrentDeferralBackoffStrategy {

    private static final int MAX_TRACKED_JOBS = 10_000;

    private final long minDelayMillis;
    private final long baseDelayMillis;
    private final long maxDelayMillis;
    private final DoubleSupplier randomSupplier;
    private final ConcurrentHashMap<UUID, Integer> consecutiveDeferrals = new ConcurrentHashMap<>();

    @Autowired
    public ConcurrentDeferralBackoffStrategy(
            @Value("${quill.jobs.deferral-min-delay-ms:1000}") long minDelayMillis,
            @Value("${quill.jobs.deferral-base-delay-ms:2000}") long baseDelayMillis,
            @Value("${quill.jobs.deferral-max-delay-ms:30000}") long maxDelayMillis) {
        this(
                Duration.ofMillis(minDelayMillis),
                Duration.ofMillis(baseDelayMillis),
                Duration.ofMillis(maxDelayMillis),
                () -> ThreadLocalRandom.current().nextDouble());
    }

    public ConcurrentDeferralBackoffStrategy(
            Duration minDelay,
            Duration baseDelay,
            Duration maxDelay,
            DoubleSupplier randomSupplier) {
        Objects.requireNonNull(minDelay, "minDelay must not be null");
        Objects.requireNonNull(baseDelay, "baseDelay must not be null");
        Objects.requireNonNull(maxDelay, "maxDelay must not be null");
        this.randomSupplier = Objects.requireNonNull(randomSupplier, "randomSupplier must not be null");

        this.minDelayMillis = Math.max(100L, minDelay.toMillis());
        this.maxDelayMillis = Math.max(this.minDelayMillis, maxDelay.toMillis());
        this.baseDelayMillis = Math.max(this.minDelayMillis, Math.min(this.maxDelayMillis, baseDelay.toMillis()));
    }

    public Duration nextDelay(UUID jobId) {
        Objects.requireNonNull(jobId, "jobId must not be null");
        if (consecutiveDeferrals.size() >= MAX_TRACKED_JOBS && !consecutiveDeferrals.containsKey(jobId)) {
            consecutiveDeferrals.clear();
        }
        int deferralCount = consecutiveDeferrals.merge(jobId, 1, Integer::sum);
        int exponent = Math.min(deferralCount - 1, 10);
        double exponentialMs = baseDelayMillis * Math.pow(2.0d, exponent);
        double upperBoundMs = Math.min(maxDelayMillis, Math.max(minDelayMillis, exponentialMs));

        double sample = randomSupplier.getAsDouble();
        double boundedSample = Double.isNaN(sample) ? 0.5d : Math.max(0.0d, Math.min(1.0d, sample));
        double jitteredMs = upperBoundMs * (0.5d + 0.5d * boundedSample);
        long delayMs = Math.round(Math.max(minDelayMillis, Math.min(maxDelayMillis, jitteredMs)));
        return Duration.ofMillis(delayMs);
    }

    public void reset(UUID jobId) {
        if (jobId != null) {
            consecutiveDeferrals.remove(jobId);
        }
    }
}
