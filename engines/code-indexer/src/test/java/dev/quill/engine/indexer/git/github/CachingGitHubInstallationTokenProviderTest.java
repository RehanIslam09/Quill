package dev.quill.engine.indexer.git.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.quill.engine.indexer.git.github.GitHubAppTokenException.ErrorKind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CachingGitHubInstallationTokenProviderTest {

    @Test
    void reusesTokenUntilSafetyMarginRefreshesNearExpiryAndIsolatesInstallations() {
        GitHubInstallationTokenClient delegate = mock(GitHubInstallationTokenClient.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-20T18:00:00Z"));
        var cache = new CachingGitHubInstallationTokenProvider(delegate, Duration.ofMinutes(5), clock);

        when(delegate.createInstallationAccessToken(10L))
                .thenReturn(new GitHubInstallationToken("tok-10-a", Instant.parse("2026-12-20T19:00:00Z")))
                .thenReturn(new GitHubInstallationToken("tok-10-b", Instant.parse("2026-12-20T20:00:00Z")));
        when(delegate.createInstallationAccessToken(20L))
                .thenReturn(new GitHubInstallationToken("tok-20-a", Instant.parse("2026-12-20T19:00:00Z")));

        assertEquals("tok-10-a", cache.createInstallationAccessToken(10L).token());
        assertEquals("tok-20-a", cache.createInstallationAccessToken(20L).token());

        // Advance 54 minutes: still outside 5-minute safety margin -> cache hit
        clock.advance(Duration.ofMinutes(54));
        assertEquals("tok-10-a", cache.createInstallationAccessToken(10L).token());
        verify(delegate, times(1)).createInstallationAccessToken(10L);

        // Advance 1 minute to 18:55:00 (within 5-minute safety margin of 19:00:00) -> refreshes 10L only
        clock.advance(Duration.ofMinutes(1));
        assertEquals("tok-10-b", cache.createInstallationAccessToken(10L).token());
        verify(delegate, times(2)).createInstallationAccessToken(10L);
        verify(delegate, times(1)).createInstallationAccessToken(20L);
        assertFalse(cache.toString().contains("tok-10-b"));
    }

    @Test
    void avoidsConcurrentDuplicateRefreshesForSameInstallation() throws Exception {
        GitHubInstallationTokenClient delegate = mock(GitHubInstallationTokenClient.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-20T18:00:00Z"));
        var cache = new CachingGitHubInstallationTokenProvider(delegate, Duration.ofMinutes(5), clock);

        AtomicInteger delegateCalls = new AtomicInteger();
        when(delegate.createInstallationAccessToken(77L)).thenAnswer(inv -> {
            delegateCalls.incrementAndGet();
            Thread.sleep(50L);
            return new GitHubInstallationToken("tok-concurrent", Instant.parse("2026-12-20T19:00:00Z"));
        });

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return cache.createInstallationAccessToken(77L).token();
                }));
            }
            ready.await();
            go.countDown();

            for (Future<String> future : futures) {
                assertEquals("tok-concurrent", future.get());
            }
            assertEquals(1, delegateCalls.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectsExpiredTokenReturnedByDelegate() {
        GitHubInstallationTokenClient delegate = mock(GitHubInstallationTokenClient.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-20T18:00:00Z"));
        var cache = new CachingGitHubInstallationTokenProvider(delegate, Duration.ofMinutes(5), clock);

        when(delegate.createInstallationAccessToken(10L))
                .thenReturn(new GitHubInstallationToken("tok-expired", Instant.parse("2026-12-20T17:59:59Z")));

        GitHubAppTokenException ex = assertThrows(
                GitHubAppTokenException.class, () -> cache.createInstallationAccessToken(10L));
        assertEquals(ErrorKind.INVALID_RESPONSE, ex.getErrorKind());
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        private void advance(Duration duration) {
            current.updateAndGet(t -> t.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
