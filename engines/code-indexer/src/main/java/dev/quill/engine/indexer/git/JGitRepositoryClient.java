package dev.quill.engine.indexer.git;

import dev.quill.engine.indexer.diff.DiffLimits;
import dev.quill.engine.indexer.diff.JGitDiffEngine;
import dev.quill.engine.indexer.diff.ThreeDotDiffResult;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import java.io.IOException;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand.ResetType;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.InvalidRemoteException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.errors.UnsupportedCredentialItem;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.Transport;
import org.eclipse.jgit.transport.TransportHttp;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.transport.http.HttpConnection;
import org.eclipse.jgit.transport.http.HttpConnectionFactory;

/**
 * Eclipse JGit implementation of {@link GitRepositoryClient}.
 * Uses pure Java Git operations with submodules disabled and zero shell execution.
 */
public class JGitRepositoryClient implements GitRepositoryClient {

    private static final int NETWORK_TIMEOUT_SECONDS = 30;

    private final RemoteRepositoryValidator validator;
    private final JGitDiffEngine diffEngine;

    public JGitRepositoryClient(RemoteRepositoryValidator validator) {
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
        this.diffEngine = new JGitDiffEngine(this.validator);
    }

    @Override
    public void cloneRepository(URI remoteUri, Path targetDirectory, Optional<GitCredentials> credentials) {
        validator.validateRemoteUri(remoteUri.toString());
        try {
            Files.createDirectories(targetDirectory);
            var cloneCmd = Git.cloneRepository()
                    .setURI(remoteUri.toString())
                    .setDirectory(targetDirectory.toFile())
                    .setCloneAllBranches(true)
                    .setCloneSubmodules(false)
                    .setNoCheckout(true)
                    .setTimeout(NETWORK_TIMEOUT_SECONDS)
                    .setTransportConfigCallback(transport -> configureTransportSecurity(transport));
            credentials.ifPresent(c ->
                    cloneCmd.setCredentialsProvider(hostScopedCredentialsProvider(remoteUri, c)));
            try (Git git = cloneCmd.call()) {
                // Cloned with noCheckout; exact commit checkout happens explicitly
                git.getRepository().getObjectDatabase();
            }
        } catch (InvalidRemoteException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Failed to clone remote repository: remote is inaccessible or does not exist");
        } catch (TransportException ex) {
            throw classifyTransportException("Failed to clone remote repository", ex);
        } catch (GitAPIException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.CORRUPTED_WORKSPACE, "Git clone failed", ex);
        } catch (IOException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.IO_ERROR, "Failed to prepare clone target directory", ex);
        }
    }

    @Override
    public void fetchUpdates(Path repositoryDirectory, URI expectedRemoteUri, Optional<GitCredentials> credentials) {
        if (!isValidRepository(repositoryDirectory, expectedRemoteUri)) {
            throw new RepositoryIngestionException(
                    FailureKind.CORRUPTED_WORKSPACE,
                    "Existing workspace is invalid or remote mismatch");
        }
        try (Git git = Git.open(repositoryDirectory.toFile())) {
            var fetchCmd = git.fetch()
                    .setRemote(Constants.DEFAULT_REMOTE_NAME)
                    .setRefSpecs(
                            new RefSpec("+refs/heads/*:refs/remotes/origin/*"),
                            new RefSpec("+refs/pull/*/head:refs/remotes/origin/pr/*"))
                    .setRemoveDeletedRefs(true)
                    .setTimeout(NETWORK_TIMEOUT_SECONDS)
                    .setTransportConfigCallback(transport -> configureTransportSecurity(transport));
            credentials.ifPresent(c ->
                    fetchCmd.setCredentialsProvider(hostScopedCredentialsProvider(expectedRemoteUri, c)));
            fetchCmd.call();
        } catch (InvalidRemoteException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Failed to fetch updates from remote repository: remote is inaccessible or does not exist");
        } catch (TransportException ex) {
            String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
            if (msg.contains("pull/") && (msg.contains("not found") || msg.contains("no matching"))) {
                fetchStandardBranchesOnly(repositoryDirectory, expectedRemoteUri, credentials);
                return;
            }
            throw classifyTransportException("Failed to fetch updates from remote repository", ex);
        } catch (GitAPIException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.CORRUPTED_WORKSPACE, "Git fetch failed", ex);
        } catch (IOException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.CORRUPTED_WORKSPACE, "Failed to open repository for fetch", ex);
        }
    }

    private void fetchStandardBranchesOnly(
            Path repositoryDirectory,
            URI expectedRemoteUri,
            Optional<GitCredentials> credentials) {
        try (Git git = Git.open(repositoryDirectory.toFile())) {
            var fetchCmd = git.fetch()
                    .setRemote(Constants.DEFAULT_REMOTE_NAME)
                    .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/origin/*"))
                    .setRemoveDeletedRefs(true)
                    .setTimeout(NETWORK_TIMEOUT_SECONDS)
                    .setTransportConfigCallback(transport -> configureTransportSecurity(transport));
            credentials.ifPresent(c ->
                    fetchCmd.setCredentialsProvider(hostScopedCredentialsProvider(expectedRemoteUri, c)));
            fetchCmd.call();
        } catch (InvalidRemoteException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Failed to fetch branches from remote repository: remote is inaccessible or does not exist");
        } catch (TransportException ex) {
            throw classifyTransportException("Failed to fetch branches from remote repository", ex);
        } catch (GitAPIException | IOException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.CORRUPTED_WORKSPACE, "Git branch fetch failed", ex);
        }
    }

    @Override
    public boolean isValidRepository(Path repositoryDirectory, URI expectedRemoteUri) {
        Path gitDir = repositoryDirectory.resolve(Constants.DOT_GIT);
        if (!Files.isDirectory(repositoryDirectory) || !Files.isDirectory(gitDir)) {
            return false;
        }
        try (Git git = Git.open(repositoryDirectory.toFile())) {
            Repository repo = git.getRepository();
            String configuredUrl = repo.getConfig().getString("remote", Constants.DEFAULT_REMOTE_NAME, "url");
            if (configuredUrl == null) {
                return false;
            }
            return expectedRemoteUri.toString().equals(configuredUrl);
        } catch (IOException ex) {
            return false;
        }
    }

    @Override
    public boolean hasCommit(Path repositoryDirectory, String commitSha) {
        String normalizedSha = validator.validateCommitSha(commitSha);
        try (Git git = Git.open(repositoryDirectory.toFile())) {
            Repository repo = git.getRepository();
            ObjectId id = ObjectId.fromString(normalizedSha);
            if (!repo.getObjectDatabase().has(id)) {
                return false;
            }
            try (RevWalk revWalk = new RevWalk(repo)) {
                revWalk.parseCommit(id);
                return true;
            }
        } catch (IOException ex) {
            return false;
        }
    }

    @Override
    public String checkoutExactCommit(Path repositoryDirectory, String commitSha) {
        String normalizedSha = validator.validateCommitSha(commitSha);
        if (!hasCommit(repositoryDirectory, normalizedSha)) {
            throw new RepositoryIngestionException(
                    FailureKind.REVISION_NOT_FOUND,
                    "Requested commit SHA is not available in repository: " + normalizedSha);
        }
        try (Git git = Git.open(repositoryDirectory.toFile())) {
            git.reset()
                    .setMode(ResetType.HARD)
                    .setRef(normalizedSha)
                    .call();
            git.clean()
                    .setCleanDirectories(true)
                    .setForce(true)
                    .call();

            Optional<String> headSha = getHeadCommit(repositoryDirectory);
            if (headSha.isEmpty() || !normalizedSha.equals(headSha.get())) {
                throw new RepositoryIngestionException(
                        FailureKind.CORRUPTED_WORKSPACE,
                        "Checked-out HEAD does not match requested SHA: " + normalizedSha);
            }
            return headSha.get();
        } catch (GitAPIException | IOException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.CORRUPTED_WORKSPACE,
                    "Failed to check out exact commit SHA: " + normalizedSha,
                    ex);
        }
    }

    @Override
    public Optional<String> getHeadCommit(Path repositoryDirectory) {
        try (Git git = Git.open(repositoryDirectory.toFile())) {
            ObjectId head = git.getRepository().resolve(Constants.HEAD);
            return head == null ? Optional.empty() : Optional.of(head.name());
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    @Override
    public ThreeDotDiffResult computeThreeDotDiff(
            Path repositoryDirectory,
            String baseCommitSha,
            String headCommitSha,
            DiffLimits limits,
            BooleanSupplier cancellationCheck) {
        return diffEngine.computeThreeDotDiff(
                repositoryDirectory, baseCommitSha, headCommitSha, limits, cancellationCheck);
    }

    private static RepositoryIngestionException classifyTransportException(String prefix, TransportException ex) {
        String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
        if (msg.contains("redirection blocked") || (msg.contains("redirect") && msg.contains("not allowed"))) {
            return new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    prefix + ": remote redirection blocked");
        }
        if (msg.contains("not authorized")
                || msg.contains("authentication")
                || msg.contains("401")
                || msg.contains("403")
                || msg.contains("credentials")) {
            return new RepositoryIngestionException(
                    FailureKind.AUTHENTICATION_FAILED,
                    prefix + ": authentication required or denied");
        }
        if (msg.contains("not found") || msg.contains("does not exist") || msg.contains("404")) {
            return new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    prefix + ": remote repository not found");
        }
        return new RepositoryIngestionException(
                FailureKind.TRANSIENT_NETWORK_ERROR,
                prefix + ": transient transport failure",
                ex);
    }

    private void configureTransportSecurity(Transport transport) {
        if (transport instanceof TransportHttp httpTransport) {
            HttpConnectionFactory delegate = httpTransport.getHttpConnectionFactory();
            httpTransport.setHttpConnectionFactory(new ValidatingHttpConnectionFactory(delegate, validator));
        }
    }

    private static CredentialsProvider hostScopedCredentialsProvider(
            URI expectedRemoteUri,
            GitCredentials credentials) {
        var delegate = new UsernamePasswordCredentialsProvider(credentials.username(), credentials.token());
        return new CredentialsProvider() {
            @Override
            public boolean isInteractive() {
                return false;
            }

            @Override
            public boolean supports(CredentialItem... items) {
                return delegate.supports(items);
            }

            @Override
            public boolean get(URIish uri, CredentialItem... items) throws UnsupportedCredentialItem {
                if (!matchesExpectedOrigin(expectedRemoteUri, uri)) {
                    return false;
                }
                return delegate.get(uri, items);
            }
        };
    }

    private static boolean matchesExpectedOrigin(URI expected, URIish actual) {
        if (expected == null || actual == null) {
            return false;
        }
        String expectedScheme = expected.getScheme();
        String expectedHost = expected.getHost();
        if (expectedScheme == null || expectedHost == null) {
            return false;
        }
        if (!expectedScheme.equalsIgnoreCase(actual.getScheme())
                || !expectedHost.equalsIgnoreCase(actual.getHost())) {
            return false;
        }
        return expected.getPort() == actual.getPort();
    }

    private record ValidatingHttpConnectionFactory(
            HttpConnectionFactory delegate,
            RemoteRepositoryValidator validator) implements HttpConnectionFactory {

        @Override
        public HttpConnection create(URL url) throws IOException {
            validator.validateRemoteUri(url.toString());
            return delegate.create(url);
        }

        @Override
        public HttpConnection create(URL url, Proxy proxy) throws IOException {
            validator.validateRemoteUri(url.toString());
            return delegate.create(url, proxy);
        }
    }
}
