package dev.quill.engine.indexer.workspace;

import dev.quill.engine.indexer.git.GitCredentialProvider;
import dev.quill.engine.indexer.git.GitRepositoryClient;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import java.net.URI;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * Resolves and verifies exact commit SHAs in a repository workspace,
 * fetching missing objects if needed without ever substituting a branch tip.
 */
public class GitRevisionResolver {

    private final GitRepositoryClient gitClient;
    private final GitCredentialProvider credentialProvider;
    private final RemoteRepositoryValidator validator;

    public GitRevisionResolver(
            GitRepositoryClient gitClient,
            GitCredentialProvider credentialProvider,
            RemoteRepositoryValidator validator) {
        this.gitClient = Objects.requireNonNull(gitClient, "gitClient must not be null");
        this.credentialProvider = Objects.requireNonNull(credentialProvider, "credentialProvider must not be null");
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
    }

    /**
     * Ensures the exact commit SHA exists locally (fetching once if missing) and returns its normalized SHA.
     */
    public String ensureCommitAvailable(UUID repositoryId, Path repoDir, URI remoteUri, String commitSha) {
        String normalizedSha = validator.validateCommitSha(commitSha);
        if (!gitClient.hasCommit(repoDir, normalizedSha)) {
            var creds = credentialProvider.resolveCredentials(repositoryId, remoteUri);
            gitClient.fetchUpdates(repoDir, remoteUri, creds);
        }
        if (!gitClient.hasCommit(repoDir, normalizedSha)) {
            throw new RepositoryIngestionException(
                    FailureKind.REVISION_NOT_FOUND,
                    "Requested commit SHA could not be resolved in repository: " + normalizedSha);
        }
        return normalizedSha;
    }

    /**
     * Ensures the exact commit SHA is available and checks it out as detached HEAD, verifying HEAD matches.
     */
    public String checkoutExactRevision(UUID repositoryId, Path repoDir, URI remoteUri, String commitSha) {
        String normalizedSha = ensureCommitAvailable(repositoryId, repoDir, remoteUri, commitSha);
        return gitClient.checkoutExactCommit(repoDir, normalizedSha);
    }
}
