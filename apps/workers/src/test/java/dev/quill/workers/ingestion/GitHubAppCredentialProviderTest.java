package dev.quill.workers.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.quill.engine.indexer.git.GitCredentials;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.engine.indexer.git.github.CachingGitHubInstallationTokenProvider;
import dev.quill.engine.indexer.git.github.GitHubAppTokenException;
import dev.quill.engine.indexer.git.github.GitHubAppTokenException.ErrorKind;
import dev.quill.engine.indexer.git.github.GitHubInstallationToken;
import dev.quill.engine.indexer.git.github.GitHubInstallationTokenClient;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.RepositoryGitAuthContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GitHubAppCredentialProviderTest {

    private static final URI VALID_GITHUB_URI = URI.create("https://github.com/acme/orders.git");

    @Test
    void returnsCredentialsForActivePrivateInstallationAndMasksToString() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        GitHubInstallationTokenClient tokenClient = mock(GitHubInstallationTokenClient.class);
        var provider = new GitHubAppCredentialProvider(
                jobRepository, tokenClient, permissiveGithubValidator(), new SimpleMeterRegistry());

        UUID repoId = UUID.randomUUID();
        when(jobRepository.loadRepositoryGitAuthContext(repoId)).thenReturn(Optional.of(
                new RepositoryGitAuthContext(repoId, true, "ACTIVE", UUID.randomUUID(), 555L, "ACTIVE")));
        when(tokenClient.isConfigured()).thenReturn(true);
        when(tokenClient.createInstallationAccessToken(555L)).thenReturn(
                new GitHubInstallationToken("ghs_private_secret", Instant.now().plusSeconds(3600)));

        Optional<GitCredentials> result = provider.resolveCredentials(repoId, VALID_GITHUB_URI);

        assertThat(result).isPresent();
        assertThat(result.get().username()).isEqualTo("x-access-token");
        assertThat(result.get().token()).isEqualTo("ghs_private_secret");
        assertThat(result.get().toString()).doesNotContain("ghs_private_secret");
    }

    @Test
    void handlesPublicRepositoryWithConfiguredOrUnconfiguredApp() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        GitHubInstallationTokenClient tokenClient = mock(GitHubInstallationTokenClient.class);
        var provider = new GitHubAppCredentialProvider(
                jobRepository, tokenClient, permissiveGithubValidator(), new SimpleMeterRegistry());

        UUID repoId = UUID.randomUUID();
        when(jobRepository.loadRepositoryGitAuthContext(repoId)).thenReturn(Optional.of(
                new RepositoryGitAuthContext(repoId, false, "ACTIVE", UUID.randomUUID(), 123L, "ACTIVE")));

        // Public repo when App credentials are not configured -> unauthenticated allowed
        when(tokenClient.isConfigured()).thenReturn(false);
        assertThat(provider.resolveCredentials(repoId, VALID_GITHUB_URI)).isEmpty();
        verify(tokenClient, never()).createInstallationAccessToken(123L);

        // Public repo when App credentials ARE configured -> returns installation credentials
        when(tokenClient.isConfigured()).thenReturn(true);
        when(tokenClient.createInstallationAccessToken(123L)).thenReturn(
                new GitHubInstallationToken("ghs_public_token", Instant.now().plusSeconds(3600)));
        assertThat(provider.resolveCredentials(repoId, VALID_GITHUB_URI))
                .contains(new GitCredentials("x-access-token", "ghs_public_token"));
    }

    @Test
    void failsClosedWhenPrivateRepositoryLacksAppConfiguration() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        GitHubInstallationTokenClient tokenClient = mock(GitHubInstallationTokenClient.class);
        var provider = new GitHubAppCredentialProvider(
                jobRepository, tokenClient, permissiveGithubValidator(), new SimpleMeterRegistry());

        UUID repoId = UUID.randomUUID();
        when(jobRepository.loadRepositoryGitAuthContext(repoId)).thenReturn(Optional.of(
                new RepositoryGitAuthContext(repoId, true, "ACTIVE", UUID.randomUUID(), 999L, "ACTIVE")));
        when(tokenClient.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> provider.resolveCredentials(repoId, VALID_GITHUB_URI))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> assertThat(((RepositoryIngestionException) ex).getFailureKind())
                        .isEqualTo(FailureKind.AUTHENTICATION_FAILED));
    }

    @Test
    void rejectsMissingOrInvalidRepositoryAndInactiveInstallation() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        GitHubInstallationTokenClient tokenClient = mock(GitHubInstallationTokenClient.class);
        var provider = new GitHubAppCredentialProvider(
                jobRepository, tokenClient, permissiveGithubValidator(), new SimpleMeterRegistry());

        assertThatThrownBy(() -> provider.resolveCredentials(null, VALID_GITHUB_URI))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> assertThat(((RepositoryIngestionException) ex).getFailureKind())
                        .isEqualTo(FailureKind.AUTHENTICATION_FAILED));

        UUID missingRepoId = UUID.randomUUID();
        when(jobRepository.loadRepositoryGitAuthContext(missingRepoId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> provider.resolveCredentials(missingRepoId, VALID_GITHUB_URI))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> assertThat(((RepositoryIngestionException) ex).getFailureKind())
                        .isEqualTo(FailureKind.AUTHENTICATION_FAILED));

        UUID suspendedRepoId = UUID.randomUUID();
        when(jobRepository.loadRepositoryGitAuthContext(suspendedRepoId)).thenReturn(Optional.of(
                new RepositoryGitAuthContext(suspendedRepoId, true, "ACTIVE", UUID.randomUUID(), 77L, "SUSPENDED")));
        assertThatThrownBy(() -> provider.resolveCredentials(suspendedRepoId, VALID_GITHUB_URI))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> assertThat(((RepositoryIngestionException) ex).getFailureKind())
                        .isEqualTo(FailureKind.AUTHENTICATION_FAILED));

        UUID deletingRepoId = UUID.randomUUID();
        when(jobRepository.loadRepositoryGitAuthContext(deletingRepoId)).thenReturn(Optional.of(
                new RepositoryGitAuthContext(
                        deletingRepoId, false, "PENDING_DELETE", UUID.randomUUID(), 77L, "ACTIVE")));
        assertThatThrownBy(() -> provider.resolveCredentials(deletingRepoId, VALID_GITHUB_URI))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> assertThat(((RepositoryIngestionException) ex).getFailureKind())
                        .isEqualTo(FailureKind.AUTHENTICATION_FAILED));
    }

    @Test
    void rejectsNonGitHubAndNonHttpsRemotesAndAllowsLocalFileUriInTestMode() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        GitHubInstallationTokenClient tokenClient = mock(GitHubInstallationTokenClient.class);
        var prodProvider = new GitHubAppCredentialProvider(
                jobRepository, tokenClient, permissiveGithubValidator(), new SimpleMeterRegistry());

        UUID repoId = UUID.randomUUID();
        assertThatThrownBy(() -> prodProvider.resolveCredentials(repoId, URI.create("https://gitlab.com/acme/a.git")))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> assertThat(((RepositoryIngestionException) ex).getFailureKind())
                        .isEqualTo(FailureKind.INVALID_REMOTE_URL));

        assertThatThrownBy(() -> prodProvider.resolveCredentials(repoId, URI.create("http://github.com/acme/a.git")))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> assertThat(((RepositoryIngestionException) ex).getFailureKind())
                        .isEqualTo(FailureKind.INVALID_REMOTE_URL));

        verify(jobRepository, never()).loadRepositoryGitAuthContext(repoId);

        var fileTestProvider = new GitHubAppCredentialProvider(
                jobRepository, tokenClient, new RemoteRepositoryValidator(true), new SimpleMeterRegistry());
        assertThat(fileTestProvider.resolveCredentials(repoId, URI.create("file:///tmp/local-repo"))).isEmpty();
    }

    @Test
    void mapsTokenGenerationFailuresAndNeverFallsBackToAnonymousForPrivateRepos() {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        GitHubInstallationTokenClient tokenClient = mock(GitHubInstallationTokenClient.class);
        var provider = new GitHubAppCredentialProvider(
                jobRepository, tokenClient, permissiveGithubValidator(), new SimpleMeterRegistry());

        UUID repoId = UUID.randomUUID();
        when(jobRepository.loadRepositoryGitAuthContext(repoId)).thenReturn(Optional.of(
                new RepositoryGitAuthContext(repoId, true, "ACTIVE", UUID.randomUUID(), 88L, "ACTIVE")));
        when(tokenClient.isConfigured()).thenReturn(true);

        when(tokenClient.createInstallationAccessToken(88L))
                .thenThrow(new GitHubAppTokenException(ErrorKind.RATE_LIMITED, "rate limited"))
                .thenThrow(new GitHubAppTokenException(ErrorKind.AUTHENTICATION_FAILED, "bad jwt"));

        assertThatThrownBy(() -> provider.resolveCredentials(repoId, VALID_GITHUB_URI))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> {
                    var ingestionEx = (RepositoryIngestionException) ex;
                    assertThat(ingestionEx.getFailureKind()).isEqualTo(FailureKind.TRANSIENT_NETWORK_ERROR);
                    assertThat(ingestionEx.isRetryable()).isTrue();
                });

        assertThatThrownBy(() -> provider.resolveCredentials(repoId, VALID_GITHUB_URI))
                .isInstanceOf(RepositoryIngestionException.class)
                .satisfies(ex -> {
                    var ingestionEx = (RepositoryIngestionException) ex;
                    assertThat(ingestionEx.getFailureKind()).isEqualTo(FailureKind.AUTHENTICATION_FAILED);
                    assertThat(ingestionEx.isRetryable()).isFalse();
                });
    }

    @Test
    void reusesCachedTokenRefreshesNearExpiryAndSerializesConcurrentRequests() throws Exception {
        WorkerJobRepository jobRepository = mock(WorkerJobRepository.class);
        GitHubInstallationTokenClient delegate = mock(GitHubInstallationTokenClient.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-20T18:00:00Z"));
        var cachingClient = new CachingGitHubInstallationTokenProvider(delegate, Duration.ofMinutes(5), clock);
        var provider = new GitHubAppCredentialProvider(
                jobRepository, cachingClient, permissiveGithubValidator(), new SimpleMeterRegistry());

        UUID repoId = UUID.randomUUID();
        when(jobRepository.loadRepositoryGitAuthContext(repoId)).thenReturn(Optional.of(
                new RepositoryGitAuthContext(repoId, true, "ACTIVE", UUID.randomUUID(), 300L, "ACTIVE")));
        when(delegate.isConfigured()).thenReturn(true);

        AtomicInteger calls = new AtomicInteger();
        when(delegate.createInstallationAccessToken(300L)).thenAnswer(inv -> {
            int call = calls.incrementAndGet();
            if (call == 1) {
                Thread.sleep(40L);
                return new GitHubInstallationToken("ghs_first", Instant.parse("2026-12-20T19:00:00Z"));
            }
            return new GitHubInstallationToken("ghs_refreshed", Instant.parse("2026-12-20T20:00:00Z"));
        });

        // Concurrent cold requests -> single delegate call
        int threads = 6;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return provider.resolveCredentials(repoId, VALID_GITHUB_URI).orElseThrow().token();
                }));
            }
            ready.await();
            start.countDown();
            for (Future<String> future : futures) {
                assertThat(future.get()).isEqualTo("ghs_first");
            }
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // Advance within 5-minute refresh window -> refreshes cleanly
        clock.advance(Duration.ofMinutes(56));
        assertThat(provider.resolveCredentials(repoId, VALID_GITHUB_URI).orElseThrow().token())
                .isEqualTo("ghs_refreshed");
        verify(delegate, times(2)).createInstallationAccessToken(300L);
    }

    private static RemoteRepositoryValidator permissiveGithubValidator() {
        return new RemoteRepositoryValidator() {
            @Override
            public URI validateRemoteUri(String rawUrl) {
                return URI.create(rawUrl);
            }
        };
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> now;

        private MutableClock(Instant initial) {
            this.now = new AtomicReference<>(initial);
        }

        private void advance(Duration d) {
            now.updateAndGet(t -> t.plus(d));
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
            return now.get();
        }
    }
}
