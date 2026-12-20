package dev.quill.workers.symbol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.ParseProvenance;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.symbol.JavaSymbolIdentityGenerator;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.execution.WorkerJobExecutor;
import dev.quill.workers.ingestion.RemoteUrlResolver;
import dev.quill.workers.persistence.WorkerSymbolPersistenceRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * Integration tests verifying live Phase 2D symbol persistence, idempotency,
 * nested parent-child relationships, stale symbol cleanup, and review_findings FK safety.
 */
@SpringBootTest
@ActiveProfiles("test")
class WorkerSymbolPersistenceIT extends AbstractWorkersPostgresIntegrationTest {

    @TempDir
    static Path tempGitRoot;

    static Path localRemoteRepo;
    static String baseSha;
    static String headSha;

    @BeforeAll
    static void initLocalGitRepo() throws Exception {
        localRemoteRepo = tempGitRoot.resolve("sym-origin-repo");
        try (Git git = Git.init().setDirectory(localRemoteRepo.toFile()).call()) {
            Files.writeString(localRemoteRepo.resolve("Service.java"), "public class Service {}");
            git.add().addFilepattern("Service.java").call();
            baseSha = git.commit().setMessage("base").setAuthor("dev", "dev@quill.dev").call().getId().name();

            Files.writeString(localRemoteRepo.resolve("Service.java"), """
                    package com.example;
                    public class Service {
                        private String status;
                        public Service() {}
                        public void process(String value) {}
                        public void process(Long value) {}
                        public @interface Audited {}
                        public static class Inner {
                            public static class DeepInner {
                                public void deep() {}
                            }
                        }
                    }
                    """);
            git.add().addFilepattern("Service.java").call();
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
    private WorkerJobExecutor jobExecutor;

    @Autowired
    private WorkerSymbolPersistenceRepository symbolRepo;

    private UUID repositoryId;
    private UUID revisionId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM analysis_jobs");
        long ghId = System.nanoTime();
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, 'sym-org', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, ghId);
        repositoryId = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, 'sym-org', ?, ?, 'ACTIVE') RETURNING id",
                UUID.class, instId, ghId + 1, "sym-repo-" + ghId, "sym-org/sym-repo-" + ghId);
        UUID prId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, base_branch, "
                        + "head_branch, state) VALUES (?, 1, 'PR', 'dev', 'main', 'feat', 'OPEN') RETURNING id",
                UUID.class, repositoryId);
        revisionId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, 1, ?, ?) RETURNING id",
                UUID.class, prId, repositoryId, baseSha, headSha);
    }

    @Test
    void shouldPersistSymbolsIdempotentlyHandleNestingAndCleanStaleSymbolsSafely() {
        UUID jobId = insertJob("idem-sym-1-" + UUID.randomUUID());
        assertTrue(jobExecutor.processNextAvailableJob());

        UUID versionId = jdbcTemplate.queryForObject(
                "SELECT repository_version_id FROM analysis_jobs WHERE id = ?", UUID.class, jobId);
        assertNotNull(versionId);

        Integer symCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbols WHERE repository_version_id = ?", Integer.class, versionId);
        // Service, status, ctor, process(String), process(Long), Audited, Inner, DeepInner, deep = 9
        assertEquals(9, symCount);

        // Verify distinct overloads, ANNOTATION kind, and 3-level parent_symbol_id chain
        UUID deepId = jdbcTemplate.queryForObject(
                "SELECT id FROM symbols WHERE repository_version_id = ? AND symbol_key = ?",
                UUID.class, versionId, "java:v1:CLASS:com.example.Service.Inner.DeepInner");
        UUID innerId = jdbcTemplate.queryForObject(
                "SELECT parent_symbol_id FROM symbols WHERE id = ?", UUID.class, deepId);
        assertNotNull(innerId);
        UUID outerId = jdbcTemplate.queryForObject(
                "SELECT parent_symbol_id FROM symbols WHERE id = ?", UUID.class, innerId);
        assertNotNull(outerId);

        String annKind = jdbcTemplate.queryForObject(
                "SELECT kind FROM symbols WHERE repository_version_id = ? AND symbol_key = ?",
                String.class, versionId, "java:v1:ANNOTATION:com.example.Service.Audited");
        assertEquals("ANNOTATION", annKind);

        // Attach a review_finding to process(String) and verify idempotent re-run preserves symbol_id
        UUID processStrId = jdbcTemplate.queryForObject(
                "SELECT id FROM symbols WHERE repository_version_id = ? AND symbol_key = ?",
                UUID.class, versionId, "java:v1:METHOD:com.example.Service#process(String)");
        UUID findingId = jdbcTemplate.queryForObject(
                "INSERT INTO review_findings (repository_id, pull_request_revision_id, analysis_job_id, "
                        + "analyzed_repository_version_id, symbol_id, source, severity, category, "
                        + "file_path, start_line, end_line, confidence, title, body) "
                        + "VALUES (?, ?, ?, ?, ?, 'DETERMINISTIC', 'LOW', 'STYLE', 'Service.java', "
                        + "5, 5, 0.9, 'Test', 'Body') RETURNING id",
                UUID.class, repositoryId, revisionId, jobId, versionId, processStrId);

        UUID job2 = insertJob("idem-sym-2-" + UUID.randomUUID());
        assertTrue(jobExecutor.processNextAvailableJob());
        UUID preservedProcessId = jdbcTemplate.queryForObject(
                "SELECT id FROM symbols WHERE repository_version_id = ? AND symbol_key = ?",
                UUID.class, versionId, "java:v1:METHOD:com.example.Service#process(String)");
        assertEquals(processStrId, preservedProcessId);
        assertEquals(processStrId, jdbcTemplate.queryForObject(
                "SELECT symbol_id FROM review_findings WHERE id = ?", UUID.class, findingId));

        // Stale symbol removal: re-persist Service.java with only Service class -> old methods deleted,
        // and review_findings.symbol_id becomes NULL cleanly (ON DELETE SET NULL)
        var prov = new ParseProvenance("tree-sitter-ng", "0.26.3", "tree-sitter-java", "0.23.5");
        var onlyService = new SemanticSymbol(
                "java:v1:CLASS:com.example.Service", JavaSymbolIdentityGenerator.IDENTITY_VERSION,
                null, "Service.java", "com.example.Service", "Service", JavaDeclarationKind.CLASS,
                "class Service", "public", List.of("public"), List.of(), List.of(), null,
                List.of(), List.of(), List.of(), 2, 13, 21, 300, ParseStatus.PARSED, prov);

        var stats = symbolRepo.persistChunkSymbols(
                versionId, Map.of("Service.java", List.of(onlyService)), Set.of());
        assertEquals(1, stats.symbolsPersisted());
        assertEquals(8, stats.staleSymbolsDeleted());
        assertNull(jdbcTemplate.queryForObject(
                "SELECT symbol_id FROM review_findings WHERE id = ?", UUID.class, findingId));

        // Failed file clears remaining symbols for that file
        var cleared = symbolRepo.persistChunkSymbols(versionId, Map.of(), Set.of("Service.java"));
        assertEquals(1, cleared.staleSymbolsDeleted());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbols WHERE repository_version_id = ?", Integer.class, versionId));
        assertNotEquals(jobId, job2);
    }

    private UUID insertJob(String key) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, job_type, target_sha, "
                        + "idempotency_key, status, max_attempts) "
                        + "VALUES (?, ?, 'ANALYZE_PR', ?, ?, 'PENDING', 3) RETURNING id",
                UUID.class, repositoryId, revisionId, headSha, key);
    }
}
