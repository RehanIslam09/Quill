package dev.quill.workers.ast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.ast.BatchFileOutcome;
import dev.quill.engine.indexer.ast.JavaAstExtractionContext;
import dev.quill.engine.indexer.ast.JavaBatchAstExtractor;
import dev.quill.engine.indexer.ast.JavaParseLimits;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.ExclusionReason;
import dev.quill.engine.indexer.discovery.FileCategory;
import dev.quill.engine.indexer.discovery.FileLanguage;
import dev.quill.engine.indexer.discovery.IndexabilityStatus;
import dev.quill.engine.indexer.discovery.RepositoryFileScanner;
import dev.quill.engine.indexer.discovery.RepositoryInventory;
import dev.quill.engine.indexer.git.JGitRepositoryClient;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.UnauthenticatedGitCredentialProvider;
import dev.quill.engine.indexer.git.WorkspacePathGuard;
import dev.quill.engine.indexer.workspace.FileChannelWorkspaceLockProvider;
import dev.quill.engine.indexer.workspace.RepositoryWorkspaceManager;
import dev.quill.workers.ingestion.RepositoryIngestionResult;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit/component tests for {@link JavaAstExtractionService} covering file selection,
 * chunked handoff, lease invariants, path traversal rejection, cancellation, and metrics.
 */
class JavaAstExtractionServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldSelectJavaFilesProcessInChunksAndEmitBoundedMetrics() throws Exception {
        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        Path remoteRepo = tempDir.resolve("remote-1");
        String sha = createRepoWithFiles(remoteRepo, List.of(
                "src/A.java", "src/B.java", "src/C.java", "src/D.java", "src/E.java", "README.md"));

        Path sandbox = tempDir.resolve("sandbox-1");
        var manager = createManager(sandbox);
        var meterRegistry = new SimpleMeterRegistry();
        var config = new JavaAstExtractionConfig(2, new JavaParseLimits(1024 * 1024, 32, 500, 2000L, 2, 8));
        var service = new JavaAstExtractionService(
                new JavaBatchAstExtractor(new TreeSitterJavaAstParser()), config, meterRegistry);

        List<JavaAstExtractionContext> contexts = new ArrayList<>();
        List<String> consumedPaths = new ArrayList<>();

        try (var acquired = manager.acquireWorkspace(repoId, remoteRepo.toUri().toString())) {
            acquired.checkoutExactRevision(sha);
            PrWorkspaceLease lease = wrapLease(acquired, repoId, versionId, sha);
            RepositoryInventory inventory = new RepositoryFileScanner()
                    .scan(repoId, sha, acquired.workspace().workspaceDirectory());

            AstExtractionSummary summary = service.extract(
                    UUID.randomUUID(), versionId, lease, inventory,
                    (ctx, batch) -> {
                        assertTrue(lease.isOpen(), "Lease must remain open during consumer callback");
                        contexts.add(ctx);
                        batch.results().forEach(r -> consumedPaths.add(r.filePath()));
                    });

            assertEquals(6, summary.totalDiscoveredFiles());
            assertEquals(5, summary.eligibleJavaFiles());
            assertEquals(5, summary.totalSubmitted());
            assertEquals(5, summary.parsedCleanCount());
            assertEquals(3, summary.batchesProcessed());
            assertEquals(0, summary.consumerFailures());
            assertFalse(summary.cancelled());
        }

        // Chunks: [2, 2, 1] in deterministic order
        assertEquals(3, contexts.size());
        assertEquals(0, contexts.get(0).chunkIndex());
        assertEquals(1, contexts.get(1).chunkIndex());
        assertEquals(2, contexts.get(2).chunkIndex());
        assertEquals(List.of("src/A.java", "src/B.java", "src/C.java", "src/D.java", "src/E.java"), consumedPaths);

        // Metrics emitted with bounded tags only
        assertEquals(5.0, meterRegistry.counter("quill.ast.files.submitted").count());
        assertEquals(3.0, meterRegistry.counter("quill.ast.batches.processed").count());
        for (Meter m : meterRegistry.getMeters()) {
            m.getId().getTags().forEach(tag -> {
                assertFalse(tag.getKey().contains("repository"), "Unbounded tag key: " + tag.getKey());
                assertFalse(tag.getKey().contains("file"), "Unbounded tag key: " + tag.getKey());
            });
        }
    }

    @Test
    void shouldHandleNoJavaFilesOversizedFilesAndPathTraversalSafely() throws Exception {
        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        Path remoteRepo = tempDir.resolve("remote-2");
        String sha = createRepoWithFiles(remoteRepo, List.of("README.md", "src/Big.java", "src/Ok.java"));

        Path sandbox = tempDir.resolve("sandbox-2");
        var manager = createManager(sandbox);
        var meterRegistry = new SimpleMeterRegistry();
        var config = new JavaAstExtractionConfig(10, new JavaParseLimits(32, 32, 500, 2000L, 1, 4));
        var service = new JavaAstExtractionService(
                new JavaBatchAstExtractor(new TreeSitterJavaAstParser()), config, meterRegistry);

        try (var acquired = manager.acquireWorkspace(repoId, remoteRepo.toUri().toString())) {
            acquired.checkoutExactRevision(sha);
            PrWorkspaceLease lease = wrapLease(acquired, repoId, versionId, sha);

            // Empty Java inventory
            var emptyJavaInv = new RepositoryInventory(repoId, sha, List.of(
                    new DiscoveredFile("README.md", "README.md", "md", FileLanguage.MARKDOWN,
                            FileCategory.DOCUMENTATION, 10, "h", 1, false, false, false, false,
                            ExclusionReason.NONE, IndexabilityStatus.INDEXABLE)),
                    1, 1, 0, 1L);
            AstExtractionSummary emptySum = service.extract(
                    UUID.randomUUID(), versionId, lease, emptyJavaInv, (c, b) -> {});
            assertEquals(0, emptySum.eligibleJavaFiles());
            assertEquals(0, emptySum.batchesProcessed());

            // Mixed oversized + traversal + valid
            Files.writeString(acquired.workspace().workspaceDirectory().resolve("src/Big.java"),
                    "public class Big { " + "int x;".repeat(20) + " }");
            var mixedInv = new RepositoryInventory(repoId, sha, List.of(
                    javaFile("../escape.java", 10),
                    javaFile("src/Big.java", 200),
                    javaFile("src/Ok.java", 20)),
                    3, 3, 0, 1L);

            List<BatchFileOutcome> outcomes = new ArrayList<>();
            AstExtractionSummary mixedSum = service.extract(
                    UUID.randomUUID(), versionId, lease, mixedInv,
                    (c, b) -> b.results().forEach(r -> outcomes.add(r.outcome())));

            assertEquals(3, mixedSum.eligibleJavaFiles());
            assertEquals(1, mixedSum.parsedCleanCount());
            assertEquals(1, mixedSum.resourceLimitedCount());
            assertEquals(1, mixedSum.failedCount());
            assertTrue(outcomes.contains(BatchFileOutcome.FAILED));
            assertTrue(outcomes.contains(BatchFileOutcome.SKIPPED_OVERSIZED));
            assertTrue(outcomes.contains(BatchFileOutcome.PARSED));
        }
    }

    @Test
    void shouldCancelBetweenChunksSurfaceConsumerFailureAndRejectClosedLease() throws Exception {
        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        Path remoteRepo = tempDir.resolve("remote-3");
        String sha = createRepoWithFiles(remoteRepo, List.of("src/A.java", "src/B.java", "src/C.java"));

        Path sandbox = tempDir.resolve("sandbox-3");
        var manager = createManager(sandbox);
        var meterRegistry = new SimpleMeterRegistry();
        var config = new JavaAstExtractionConfig(1, JavaParseLimits.defaults());
        var service = new JavaAstExtractionService(
                new JavaBatchAstExtractor(new TreeSitterJavaAstParser()), config, meterRegistry);

        PrWorkspaceLease closedLease;
        try (var lease = wrapLease(manager.acquireWorkspace(repoId, remoteRepo.toUri().toString()),
                repoId, versionId, sha)) {
            closedLease = lease;
            lease.workspaceLease().checkoutExactRevision(sha);
            RepositoryInventory inventory = new RepositoryFileScanner()
                    .scan(repoId, sha, lease.workspaceLease().workspace().workspaceDirectory());

            // Cancel after first chunk
            var token = new BatchCancellationToken();
            AstExtractionSummary cancelledSum = service.extract(
                    UUID.randomUUID(), versionId, lease, inventory,
                    (c, b) -> token.cancel(), token);
            assertTrue(cancelledSum.cancelled());
            assertEquals(1, cancelledSum.batchesProcessed());

            // Consumer failure surfaces AstConsumerException and increments metric
            assertThrows(AstConsumerException.class, () -> service.extract(
                    UUID.randomUUID(), versionId, lease, inventory,
                    (c, b) -> {
                        throw new IllegalStateException("db down");
                    }));
            assertEquals(1.0, meterRegistry.counter("quill.ast.consumer.failures").count());
        }

        assertFalse(closedLease.isOpen());
        var dummyInv = new RepositoryInventory(repoId, sha, List.of(), 0, 0, 0, 0L);
        assertThrows(IllegalStateException.class, () -> service.extract(
                UUID.randomUUID(), versionId, closedLease, dummyInv, (c, b) -> {}));
    }

    private static DiscoveredFile javaFile(String path, long size) {
        return new DiscoveredFile(path, Path.of(path).getFileName().toString(), "java",
                FileLanguage.JAVA, FileCategory.SOURCE_CODE, size, "hash", 1,
                false, false, false, false, ExclusionReason.NONE, IndexabilityStatus.INDEXABLE);
    }

    private static String createRepoWithFiles(Path dir, List<String> paths) throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            for (String p : paths) {
                Path target = dir.resolve(p);
                Files.createDirectories(target.getParent());
                if (p.endsWith(".java")) {
                    String name = target.getFileName().toString().replace(".java", "");
                    Files.writeString(target, "public class " + name + " {}\n");
                } else {
                    Files.writeString(target, "# readme\n");
                }
                git.add().addFilepattern(p).call();
            }
            return git.commit().setMessage("init").setAuthor("dev", "dev@quill.dev").call().getId().name();
        }
    }

    private static RepositoryWorkspaceManager createManager(Path sandbox) {
        var guard = new WorkspacePathGuard(sandbox);
        var validator = new RemoteRepositoryValidator(true);
        return new RepositoryWorkspaceManager(
                guard,
                validator,
                new JGitRepositoryClient(validator),
                new UnauthenticatedGitCredentialProvider(),
                new FileChannelWorkspaceLockProvider(guard),
                2,
                Duration.ofSeconds(10));
    }

    private static PrWorkspaceLease wrapLease(
            RepositoryWorkspaceManager.AcquiredWorkspace acquired, UUID repoId, UUID revId, String sha)
            throws Exception {
        Constructor<PrWorkspaceLease> ctor = PrWorkspaceLease.class.getDeclaredConstructor(
                RepositoryWorkspaceManager.AcquiredWorkspace.class, RepositoryIngestionResult.class);
        ctor.setAccessible(true);
        return ctor.newInstance(acquired, new RepositoryIngestionResult(repoId, revId, sha, sha, false));
    }
}
