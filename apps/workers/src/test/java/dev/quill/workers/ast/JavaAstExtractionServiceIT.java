package dev.quill.workers.ast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.BatchFileOutcome;
import dev.quill.engine.indexer.ast.ParsedJavaFile;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.discovery.FileDiscoveryResult;
import dev.quill.workers.discovery.FileDiscoveryService;
import dev.quill.workers.ingestion.RemoteUrlResolver;
import dev.quill.workers.ingestion.RepositoryIngestionService;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests verifying {@link JavaAstExtractionService} with real Spring context,
 * Testcontainers PostgreSQL 17, JGit workspace leases, and Phase 2B discovery handoff.
 */
@SpringBootTest
@ActiveProfiles("test")
class JavaAstExtractionServiceIT extends AbstractWorkersPostgresIntegrationTest {

    @TempDir
    static Path tempGitRoot;

    static Path localRemoteRepo;
    static String baseSha;
    static String headSha;

    @BeforeAll
    static void initLocalGitRepo() throws Exception {
        localRemoteRepo = tempGitRoot.resolve("ast-origin-repo");
        try (Git git = Git.init().setDirectory(localRemoteRepo.toFile()).call()) {
            Files.writeString(localRemoteRepo.resolve("Base.java"), "public class Base {}");
            git.add().addFilepattern("Base.java").call();
            baseSha = git.commit().setMessage("base").setAuthor("dev", "dev@quill.dev").call().getId().name();

            Files.writeString(localRemoteRepo.resolve("Service.java"),
                    "package dev.quill; public class Service { public void run() {} }");
            Files.writeString(localRemoteRepo.resolve("README.md"), "# docs");
            git.add().addFilepattern("Service.java").addFilepattern("README.md").call();
            headSha = git.commit().setMessage("head").setAuthor("dev", "dev@quill.dev").call().getId().name();
        }
    }

    @TestConfiguration
    static class TestGitConfig {
        @Bean
        @Primary
        RemoteRepositoryValidator testValidator() {
            return new RemoteRepositoryValidator(true);
        }

        @Bean
        @Primary
        RemoteUrlResolver testRemoteUrlResolver() {
            return fullName -> localRemoteRepo.toUri().toString();
        }
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RepositoryIngestionService ingestionService;

    @Autowired
    private FileDiscoveryService fileDiscoveryService;

    @Autowired
    private JavaAstExtractionService astExtractionService;

    private UUID repositoryId;
    private UUID revisionId;
    private UUID jobId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM analysis_jobs");
        long ghId = System.nanoTime();
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, 'ast-org', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, ghId);
        repositoryId = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, 'ast-org', ?, ?, 'ACTIVE') RETURNING id",
                UUID.class, instId, ghId + 1, "ast-repo-" + ghId, "ast-org/ast-repo-" + ghId);
        UUID prId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, base_branch, "
                        + "head_branch, state) VALUES (?, 1, 'PR', 'dev', 'main', 'feat', 'OPEN') RETURNING id",
                UUID.class, repositoryId);
        revisionId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, 1, ?, ?) RETURNING id",
                UUID.class, prId, repositoryId, baseSha, headSha);
        jobId = jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, job_type, target_sha, "
                        + "idempotency_key, status, max_attempts) "
                        + "VALUES (?, ?, 'ANALYZE_PR', ?, ?, 'RUNNING', 3) RETURNING id",
                UUID.class, repositoryId, revisionId, headSha, "idem-ast-" + UUID.randomUUID());
    }

    @Test
    void shouldExtractAstWhileHoldingPrWorkspaceLeaseAndReleaseOnSuccessAndFailure() {
        var job = new ClaimedWorkerJob(jobId, repositoryId, "ANALYZE_PR", headSha, revisionId, 1, 3, false);

        List<ParsedJavaFile> firstPass = new ArrayList<>();
        try (var lease = ingestionService.acquireForPullRequestJob(job)) {
            FileDiscoveryResult discovery = fileDiscoveryService.discoverAndPersistUnfencedForTesting(jobId, lease);
            AstExtractionSummary summary = astExtractionService.extract(
                    jobId,
                    discovery.repositoryVersionId(),
                    lease,
                    discovery.inventory(),
                    (ctx, batch) -> {
                        assertTrue(lease.isOpen());
                        assertEquals(repositoryId, ctx.repositoryId());
                        assertEquals(discovery.repositoryVersionId(), ctx.repositoryVersionId());
                        batch.results().forEach(r -> {
                            assertEquals(BatchFileOutcome.PARSED, r.outcome());
                            firstPass.add(r.parsedFile());
                        });
                    });

            assertEquals(2, summary.eligibleJavaFiles());
            assertEquals(2, summary.parsedCleanCount());
            assertEquals(1, summary.batchesProcessed());
        }

        // Lease was released cleanly; re-acquiring for same repo succeeds and consumer failure also releases lease
        assertThrows(AstConsumerException.class, () -> {
            try (var lease = ingestionService.acquireForPullRequestJob(job)) {
                FileDiscoveryResult discovery = fileDiscoveryService.discoverAndPersistUnfencedForTesting(jobId, lease);
                astExtractionService.extract(
                        jobId,
                        discovery.repositoryVersionId(),
                        lease,
                        discovery.inventory(),
                        (ctx, batch) -> {
                            throw new IllegalStateException("simulated consumer error");
                        });
            }
        });

        // Re-acquiring after consumer failure succeeds cleanly and yields deterministic ASTs
        List<ParsedJavaFile> secondPass = new ArrayList<>();
        try (var lease = ingestionService.acquireForPullRequestJob(job)) {
            FileDiscoveryResult discovery = fileDiscoveryService.discoverAndPersistUnfencedForTesting(jobId, lease);
            astExtractionService.extract(
                    jobId,
                    discovery.repositoryVersionId(),
                    lease,
                    discovery.inventory(),
                    (ctx, batch) -> batch.results().forEach(r -> secondPass.add(r.parsedFile())));
        }

        assertFalse(firstPass.isEmpty());
        assertEquals(firstPass, secondPass);
    }
}
