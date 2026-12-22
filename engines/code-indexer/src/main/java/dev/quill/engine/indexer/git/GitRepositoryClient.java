package dev.quill.engine.indexer.git;

import dev.quill.engine.indexer.diff.DiffLimits;
import dev.quill.engine.indexer.diff.ThreeDotDiffResult;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Pure Java abstraction over Git repository operations.
 */
public interface GitRepositoryClient {

    void cloneRepository(URI remoteUri, Path targetDirectory, Optional<GitCredentials> credentials);

    void fetchUpdates(Path repositoryDirectory, URI expectedRemoteUri, Optional<GitCredentials> credentials);

    boolean isValidRepository(Path repositoryDirectory, URI expectedRemoteUri);

    boolean hasCommit(Path repositoryDirectory, String commitSha);

    String checkoutExactCommit(Path repositoryDirectory, String commitSha);

    Optional<String> getHeadCommit(Path repositoryDirectory);

    ThreeDotDiffResult computeThreeDotDiff(
            Path repositoryDirectory,
            String baseCommitSha,
            String headCommitSha,
            DiffLimits limits,
            BooleanSupplier cancellationCheck);
}
