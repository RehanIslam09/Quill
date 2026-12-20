package dev.quill.engine.indexer.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.git.JGitRepositoryClient;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.engine.indexer.git.UnauthenticatedGitCredentialProvider;
import dev.quill.engine.indexer.git.WorkspacePathGuard;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepositoryWorkspaceManagerTest {

    @TempDir
    Path tempDir;

    private Path remoteRepoDir;
    private Path workspaceRoot;
    private String commit1;
    private String commit2;
    private RepositoryWorkspaceManager manager;

    @BeforeEach
    void setUp() throws Exception {
        remoteRepoDir = tempDir.resolve("remote-origin");
        workspaceRoot = tempDir.resolve("workspaces");

        try (Git git = Git.init().setDirectory(remoteRepoDir.toFile()).call()) {
            Files.writeString(remoteRepoDir.resolve("App.java"), "class App { int v() { return 1; } }");
            git.add().addFilepattern("App.java").call();
            commit1 = git.commit().setMessage("initial").setAuthor("dev", "dev@quill.dev").call().getId().name();

            Files.writeString(remoteRepoDir.resolve("App.java"), "class App { int v() { return 2; } }");
            git.add().addFilepattern("App.java").call();
            commit2 = git.commit().setMessage("second").setAuthor("dev", "dev@quill.dev").call().getId().name();
        }

        var validator = new RemoteRepositoryValidator(true);
        var pathGuard = new WorkspacePathGuard(workspaceRoot);
        manager = new RepositoryWorkspaceManager(
                pathGuard,
                validator,
                new JGitRepositoryClient(validator),
                new UnauthenticatedGitCredentialProvider(),
                new FileChannelWorkspaceLockProvider(pathGuard),
                4,
                Duration.ofSeconds(10));
    }

    @Test
    void shouldCloneReuseFetchCheckoutExactRevisionsAndRecoverCorruptedWorkspace() throws Exception {
        UUID repoId = UUID.randomUUID();
        String remoteUrl = remoteRepoDir.toUri().toString();

        // 1. Clone new repository & check out commit1 then commit2
        try (var lease = manager.acquireWorkspace(repoId, remoteUrl)) {
            assertFalse(lease.workspace().reused());
            assertEquals(commit1, lease.checkoutExactRevision(commit1));
            assertTrue(Files.readString(lease.workspace().workspaceDirectory().resolve("App.java"))
                    .contains("return 1"));

            assertEquals(commit2, lease.checkoutExactRevision(commit2));
            assertTrue(Files.readString(lease.workspace().workspaceDirectory().resolve("App.java"))
                    .contains("return 2"));

            // Active workspace cannot be cleaned up while locked
            assertFalse(manager.cleanupWorkspace(repoId));
        }

        // 2. Push commit3 to origin, then reuse existing workspace and fetch commit3
        String commit3;
        try (Git git = Git.open(remoteRepoDir.toFile())) {
            Files.writeString(remoteRepoDir.resolve("App.java"), "class App { int v() { return 3; } }");
            git.add().addFilepattern("App.java").call();
            commit3 = git.commit().setMessage("third").setAuthor("dev", "dev@quill.dev").call().getId().name();
        }

        try (var lease = manager.acquireWorkspace(repoId, remoteUrl)) {
            assertTrue(lease.workspace().reused());
            assertEquals(commit3, lease.checkoutExactRevision(commit3));

            // Unknown SHA fails explicitly with REVISION_NOT_FOUND
            var ex = assertThrows(RepositoryIngestionException.class,
                    () -> lease.checkoutExactRevision("deadbeef".repeat(5)));
            assertEquals(FailureKind.REVISION_NOT_FOUND, ex.getFailureKind());
        }

        // 3. Corrupt workspace .git and verify automatic clean recovery
        Path gitHead = workspaceRoot.resolve("repositories").resolve(repoId.toString()).resolve(".git").resolve("HEAD");
        Files.deleteIfExists(gitHead);
        try (var lease = manager.acquireWorkspace(repoId, remoteUrl)) {
            assertFalse(lease.workspace().reused());
            assertEquals(commit3, lease.checkoutExactRevision(commit3));
        }

        // 4. Cleanup succeeds idempotently when not in use
        assertTrue(manager.cleanupWorkspace(repoId));
        assertTrue(manager.cleanupWorkspace(repoId));
    }

    @Test
    void shouldSerializeConcurrentJobsTargetingSameRepository() throws Exception {
        UUID repoId = UUID.randomUUID();
        String remoteUrl = remoteRepoDir.toUri().toString();
        var latch = new CountDownLatch(1);

        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<String> task1 = () -> {
                latch.await();
                try (var lease = manager.acquireWorkspace(repoId, remoteUrl)) {
                    return lease.checkoutExactRevision(commit1);
                }
            };
            Callable<String> task2 = () -> {
                latch.await();
                try (var lease = manager.acquireWorkspace(repoId, remoteUrl)) {
                    return lease.checkoutExactRevision(commit2);
                }
            };

            var f1 = pool.submit(task1);
            var f2 = pool.submit(task2);
            latch.countDown();

            List<String> results = new ArrayList<>();
            results.add(f1.get());
            results.add(f2.get());
            assertTrue(results.contains(commit1));
            assertTrue(results.contains(commit2));
        }
    }
}
