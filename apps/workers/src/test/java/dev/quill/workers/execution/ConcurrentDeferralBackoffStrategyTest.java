package dev.quill.workers.execution;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ConcurrentDeferralBackoffStrategyTest {

    @Test
    void shouldApplyBoundedExponentialBackoffWithControlledJitterAndReset() {
        double[] samples = {0.0d, 0.5d, 1.0d, 1.0d, 1.0d, 1.0d};
        AtomicInteger index = new AtomicInteger(0);
        var strategy = new ConcurrentDeferralBackoffStrategy(
                Duration.ofSeconds(1),
                Duration.ofSeconds(2),
                Duration.ofSeconds(10),
                () -> samples[Math.min(index.getAndIncrement(), samples.length - 1)]);

        UUID jobId = UUID.randomUUID();

        // Attempt 1: upper = 2000ms, sample = 0.0 -> factor = 0.5 -> 1000ms (clamped at minDelay)
        assertThat(strategy.nextDelay(jobId)).isEqualTo(Duration.ofMillis(1000));
        // Attempt 2: upper = 4000ms, sample = 0.5 -> factor = 0.75 -> 3000ms
        assertThat(strategy.nextDelay(jobId)).isEqualTo(Duration.ofMillis(3000));
        // Attempt 3: upper = 8000ms, sample = 1.0 -> factor = 1.0 -> 8000ms
        assertThat(strategy.nextDelay(jobId)).isEqualTo(Duration.ofMillis(8000));
        // Attempt 4: upper = min(10000, 16000) = 10000ms, sample = 1.0 -> capped at 10000ms
        assertThat(strategy.nextDelay(jobId)).isEqualTo(Duration.ofMillis(10000));
        // Attempt 5: still capped at 10000ms
        assertThat(strategy.nextDelay(jobId)).isEqualTo(Duration.ofMillis(10000));

        strategy.reset(jobId);
        // After reset, restarts at attempt 1 (upper = 2000ms, sample = 1.0 -> 2000ms)
        assertThat(strategy.nextDelay(jobId)).isEqualTo(Duration.ofMillis(2000));
    }

    @Test
    void shouldNeverViolateMinimumFloorEvenWhenRandomIsZeroOrInvalid() {
        var strategy = new ConcurrentDeferralBackoffStrategy(
                Duration.ofMillis(1000),
                Duration.ofMillis(1500),
                Duration.ofMillis(5000),
                () -> Double.NaN);

        Duration delay = strategy.nextDelay(UUID.randomUUID());
        assertThat(delay).isBetween(Duration.ofMillis(1000), Duration.ofMillis(5000));
    }
}
