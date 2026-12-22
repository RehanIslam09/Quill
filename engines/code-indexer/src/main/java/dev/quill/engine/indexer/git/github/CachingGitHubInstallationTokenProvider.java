package dev.quill.engine.indexer.git.github;

import dev.quill.engine.indexer.git.github.GitHubAppTokenException.ErrorKind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, in-memory cache for ephemeral GitHub App installation access tokens.
 * Tokens are isolated per {@code installationId}, refreshed proactively before expiry
 * using a safety margin, serialized per installation to avoid duplicate concurrent refreshes,
 * and never persisted or included in {@code toString()}.
 */
public class CachingGitHubInstallationTokenProvider implements GitHubInstallationTokenClient {

    public static final Duration DEFAULT_REFRESH_SAFETY_MARGIN = Duration.ofMinutes(5);

    private final GitHubInstallationTokenClient delegate;
    private final Duration refreshSafetyMargin;
    private final Clock clock;
    private final ConcurrentHashMap<Long, GitHubInstallationToken> cache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Object> installationLocks = new ConcurrentHashMap<>();

    public CachingGitHubInstallationTokenProvider(GitHubInstallationTokenClient delegate) {
        this(delegate, DEFAULT_REFRESH_SAFETY_MARGIN, Clock.systemUTC());
    }

    public CachingGitHubInstallationTokenProvider(
            GitHubInstallationTokenClient delegate,
            Duration refreshSafetyMargin,
            Clock clock) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.refreshSafetyMargin = Objects.requireNonNull(
                refreshSafetyMargin, "refreshSafetyMargin must not be null");
        if (refreshSafetyMargin.isNegative()) {
            throw new IllegalArgumentException("refreshSafetyMargin must not be negative");
        }
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public boolean isConfigured() {
        return delegate.isConfigured();
    }

    @Override
    public List<String> missingConfiguration() {
        return delegate.missingConfiguration();
    }

    @Override
    public String createAppJwt() {
        return delegate.createAppJwt();
    }

    @Override
    public GitHubInstallationToken createInstallationAccessToken(long installationId) {
        Instant now = clock.instant();
        GitHubInstallationToken cached = cache.get(installationId);
        if (cached != null && !cached.isExpiredOrExpiring(now, refreshSafetyMargin)) {
            return cached;
        }

        Object lock = installationLocks.computeIfAbsent(installationId, id -> new Object());
        synchronized (lock) {
            now = clock.instant();
            cached = cache.get(installationId);
            if (cached != null && !cached.isExpiredOrExpiring(now, refreshSafetyMargin)) {
                return cached;
            }
            cache.remove(installationId);

            GitHubInstallationToken fresh = delegate.createInstallationAccessToken(installationId);
            if (fresh == null || fresh.isExpiredOrExpiring(clock.instant(), Duration.ZERO)) {
                throw new GitHubAppTokenException(
                        ErrorKind.INVALID_RESPONSE,
                        "Installation token provider returned an already-expired token");
            }
            cache.put(installationId, fresh);
            return fresh;
        }
    }

    public void invalidate(long installationId) {
        cache.remove(installationId);
    }

    public void clear() {
        cache.clear();
    }

    @Override
    public String toString() {
        return "CachingGitHubInstallationTokenProvider[cachedInstallations=" + cache.size() + "]";
    }
}
