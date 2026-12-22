package dev.quill.workers.ingestion;

import dev.quill.engine.indexer.git.GitCredentialProvider;
import dev.quill.engine.indexer.git.GitCredentials;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.engine.indexer.git.github.GitHubAppTokenException;
import dev.quill.engine.indexer.git.github.GitHubInstallationToken;
import dev.quill.engine.indexer.git.github.GitHubInstallationTokenClient;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.RepositoryGitAuthContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Resolves short-lived GitHub App installation access tokens for permitted GitHub HTTPS remotes
 * based on verified PostgreSQL repository-to-installation links.
 */
public class GitHubAppCredentialProvider implements GitCredentialProvider {

    public static final String GITHUB_USERNAME = "x-access-token";
    public static final Set<String> DEFAULT_ALLOWED_GITHUB_HOSTS = Set.of("github.com");

    private final WorkerJobRepository jobRepository;
    private final GitHubInstallationTokenClient tokenClient;
    private final RemoteRepositoryValidator validator;
    private final MeterRegistry meterRegistry;
    private final Set<String> allowedHosts;
    private final boolean requireHttps;

    public GitHubAppCredentialProvider(
            WorkerJobRepository jobRepository,
            GitHubInstallationTokenClient tokenClient,
            RemoteRepositoryValidator validator,
            MeterRegistry meterRegistry) {
        this(jobRepository, tokenClient, validator, meterRegistry, DEFAULT_ALLOWED_GITHUB_HOSTS, true);
    }

    GitHubAppCredentialProvider(
            WorkerJobRepository jobRepository,
            GitHubInstallationTokenClient tokenClient,
            RemoteRepositoryValidator validator,
            MeterRegistry meterRegistry,
            Set<String> allowedHosts,
            boolean requireHttps) {
        this.jobRepository = Objects.requireNonNull(jobRepository, "jobRepository must not be null");
        this.tokenClient = Objects.requireNonNull(tokenClient, "tokenClient must not be null");
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
        Objects.requireNonNull(allowedHosts, "allowedHosts must not be null");
        if (allowedHosts.isEmpty()) {
            throw new IllegalArgumentException("allowedHosts must not be empty");
        }
        this.allowedHosts = allowedHosts.stream()
                .map(h -> h.toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.requireHttps = requireHttps;
    }

    @Override
    public Optional<GitCredentials> resolveCredentials(UUID repositoryId, URI remoteUri) {
        if (repositoryId == null) {
            throw new RepositoryIngestionException(
                    FailureKind.AUTHENTICATION_FAILED,
                    "Repository ID is required to resolve Git credentials");
        }
        if (remoteUri == null) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Remote URI is required to resolve Git credentials");
        }

        URI validatedUri = validator.validateRemoteUri(remoteUri.toString());
        String scheme = validatedUri.getScheme() != null
                ? validatedUri.getScheme().toLowerCase(Locale.ROOT)
                : "";
        if ("file".equals(scheme)) {
            return Optional.empty();
        }
        if (requireHttps && !"https".equals(scheme)) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "GitHub App credentials require an HTTPS remote URL");
        }
        String host = validatedUri.getHost() != null
                ? validatedUri.getHost().toLowerCase(Locale.ROOT)
                : "";
        if (!allowedHosts.contains(host)) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Remote host is not an allowed GitHub host: " + host);
        }

        RepositoryGitAuthContext authContext = jobRepository.loadRepositoryGitAuthContext(repositoryId)
                .orElseThrow(() -> {
                    meterRegistry.counter("quill.git.auth.failure", "reason", "missing_installation")
                            .increment();
                    return new RepositoryIngestionException(
                            FailureKind.AUTHENTICATION_FAILED,
                            "No repository or GitHub installation found for repositoryId=" + repositoryId);
                });

        if ("PENDING_DELETE".equals(authContext.repositoryStatus())) {
            meterRegistry.counter("quill.git.auth.failure", "reason", "pending_delete").increment();
            throw new RepositoryIngestionException(
                    FailureKind.AUTHENTICATION_FAILED,
                    "Repository is marked for deletion: repositoryId=" + repositoryId);
        }
        if (!"ACTIVE".equals(authContext.installationStatus())) {
            meterRegistry.counter("quill.git.auth.failure", "reason", "inactive_installation")
                    .increment();
            throw new RepositoryIngestionException(
                    FailureKind.AUTHENTICATION_FAILED,
                    "GitHub installation is not active (status=" + authContext.installationStatus()
                            + ") for repositoryId=" + repositoryId);
        }

        if (!authContext.isPrivate() && !tokenClient.isConfigured()) {
            meterRegistry.counter("quill.git.auth.public_unauthenticated").increment();
            return Optional.empty();
        }
        if (authContext.isPrivate() && !tokenClient.isConfigured()) {
            meterRegistry.counter("quill.git.auth.failure", "reason", "not_configured").increment();
            throw new RepositoryIngestionException(
                    FailureKind.AUTHENTICATION_FAILED,
                    "GitHub App credentials are not configured for private repositoryId=" + repositoryId);
        }

        try {
            GitHubInstallationToken token = tokenClient.createInstallationAccessToken(
                    authContext.githubInstallationId());
            meterRegistry.counter("quill.git.auth.success",
                    "privateRepo", String.valueOf(authContext.isPrivate())).increment();
            return Optional.of(new GitCredentials(GITHUB_USERNAME, token.token()));
        } catch (GitHubAppTokenException ex) {
            meterRegistry.counter("quill.git.auth.failure",
                    "reason", ex.getErrorKind().name(),
                    "privateRepo", String.valueOf(authContext.isPrivate())).increment();
            FailureKind mappedKind = ex.isRetryable()
                    ? FailureKind.TRANSIENT_NETWORK_ERROR
                    : FailureKind.AUTHENTICATION_FAILED;
            throw new RepositoryIngestionException(
                    mappedKind,
                    "Failed to obtain GitHub installation credentials for repositoryId=" + repositoryId,
                    ex);
        }
    }
}
