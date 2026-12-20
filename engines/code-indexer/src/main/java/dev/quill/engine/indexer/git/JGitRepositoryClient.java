package dev.quill.engine.indexer.git;

import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand.ResetType;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

/**
 * Eclipse JGit implementation of {@link GitRepositoryClient}.
 * Uses pure Java Git operations with submodules disabled and zero shell execution.
 */
public class JGitRepositoryClient implements GitRepositoryClient {

    private static final int NETWORK_TIMEOUT_SECONDS = 30;

    private final RemoteRepositoryValidator validator;

    public JGitRepositoryClient(RemoteRepositoryValidator validator) {
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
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
                    .setTimeout(NETWORK_TIMEOUT_SECONDS);
            credentials.ifPresent(c ->
                    cloneCmd.setCredentialsProvider(new UsernamePasswordCredentialsProvider(c.username(), c.token())));
            try (Git git = cloneCmd.call()) {
                // Cloned with noCheckout; exact commit checkout happens explicitly
                git.getRepository().getObjectDatabase();
            }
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
                    .setTimeout(NETWORK_TIMEOUT_SECONDS);
            credentials.ifPresent(c ->
                    fetchCmd.setCredentialsProvider(new UsernamePasswordCredentialsProvider(c.username(), c.token())));
            fetchCmd.call();
        } catch (TransportException ex) {
            String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
            if (msg.contains("pull/") && (msg.contains("not found") || msg.contains("no matching"))) {
                fetchStandardBranchesOnly(repositoryDirectory, credentials);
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

    private void fetchStandardBranchesOnly(Path repositoryDirectory, Optional<GitCredentials> credentials) {
        try (Git git = Git.open(repositoryDirectory.toFile())) {
            var fetchCmd = git.fetch()
                    .setRemote(Constants.DEFAULT_REMOTE_NAME)
                    .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/origin/*"))
                    .setRemoveDeletedRefs(true)
                    .setTimeout(NETWORK_TIMEOUT_SECONDS);
            credentials.ifPresent(c ->
                    fetchCmd.setCredentialsProvider(new UsernamePasswordCredentialsProvider(c.username(), c.token())));
            fetchCmd.call();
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

    private static RepositoryIngestionException classifyTransportException(String prefix, TransportException ex) {
        String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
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
}
