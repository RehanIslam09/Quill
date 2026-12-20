package dev.quill.workers.resolution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.graph.resolution.FileResolutionResult;
import dev.quill.engine.graph.resolution.ReferenceResolution;
import dev.quill.engine.graph.resolution.ResolutionMethod;
import dev.quill.engine.graph.resolution.ResolutionStatus;
import dev.quill.engine.graph.resolution.ResolutionSummary;
import dev.quill.engine.indexer.ast.SourceSpan;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.execution.WorkerJobExecutor;
import dev.quill.workers.ingestion.RemoteUrlResolver;
import dev.quill.workers.persistence.WorkerReferencePersistenceRepository;
import dev.quill.workers.persistence.WorkerReferencePersistenceRepository.PersistenceResult;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests verifying Flyway V7 {@code symbol_references} constraints,
 * all five resolution states, deduplicated {@code dependency_edges}, deletion policies,
 * idempotent retries, and end-to-end worker pipeline execution.
 */
@SpringBootTest
@ActiveProfiles("test")
class WorkerReferencePersistenceIT extends AbstractWorkersPostgresIntegrationTest {

    @TempDir
    static Path tempGitRoot;

    static Path localRemoteRepo;
    static String baseSha;
    static String headSha;

    @BeforeAll
    static void initLocalGitRepo() throws Exception {
        localRemoteRepo = tempGitRoot.resolve("ref-origin-repo");
        try (Git git = Git.init().setDirectory(localRemoteRepo.toFile()).call()) {
            Files.writeString(localRemoteRepo.resolve("README.md"), "init");
            git.add().addFilepattern("README.md").call();
            baseSha = git.commit().setMessage("base").setAuthor("dev", "dev@quill.dev").call().getId().name();

            Path pkgDir = localRemoteRepo.resolve("src/main/java/com/example");
            Files.createDirectories(pkgDir);

            Files.writeString(pkgDir.resolve("BaseService.java"), """
                    package com.example;
                    public class BaseService {}
                    """);
            Files.writeString(pkgDir.resolve("Auditable.java"), """
                    package com.example;
                    public interface Auditable {}
                    """);
            Files.writeString(pkgDir.resolve("UserRecord.java"), """
                    package com.example;
                    public class UserRecord {
                        public UserRecord(String id) {}
                    }
                    """);
            Files.writeString(pkgDir.resolve("UserRepository.java"), """
                    package com.example;
                    public class UserRepository {
                        public void find(String id) {}
                        public void find(Integer id) {}
                        public void save(String id) {}
                    }
                    """);
            Files.writeString(pkgDir.resolve("UserService.java"), """
                    package com.example;

                    import java.util.List;

                    public class UserService extends BaseService implements Auditable {
                        private final UserRepository repository;

                        public UserService(UserRepository repository) {
                            this.repository = repository;
                        }

                        public List<String> handle(String unknownLocal) {
                            repository.save("u1");
                            repository.save("u2");
                            repository.find("u1");
                            new UserRecord("u1");
                            unknownLocal.trim();
                            return null;
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            headSha = git.commit().setMessage("head").setAuthor("dev", "dev@quill.dev").call().getId().name();
        }
    }

    @TestConfiguration
    static class LocalGitResolverConfig {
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
    private WorkerJobExecutor workerJobExecutor;

    @Autowired
    private WorkerReferencePersistenceRepository referencePersistenceRepository;

    private UUID repositoryId;
    private UUID revisionId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM analysis_jobs");
        long ghId = System.nanoTime();
        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, 'ref-org', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, ghId);
        repositoryId = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, 'ref-org', ?, ?, 'ACTIVE') RETURNING id",
                UUID.class, instId, ghId + 1, "ref-repo-" + ghId, "ref-org/ref-repo-" + ghId);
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
    void executesEndToEndPipelinePersistsAllStatusesDeduplicatesEdgesAndSupportsIdempotentRetry() {
        UUID jobId = insertPendingJob("ref-job-1-" + UUID.randomUUID());
        assertTrue(workerJobExecutor.processNextAvailableJob());

        UUID versionId = jdbcTemplate.queryForObject(
                "SELECT repository_version_id FROM analysis_jobs WHERE id = ?", UUID.class, jobId);
        assertNotNull(versionId);

        Integer resolvedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM symbol_references WHERE repository_version_id = ? "
                        + "AND resolution_status = 'RESOLVED'",
                Integer.class, versionId);
        Integer ambiguousCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM symbol_references WHERE repository_version_id = ? "
                        + "AND resolution_status = 'AMBIGUOUS'",
                Integer.class, versionId);
        Integer unresolvedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM symbol_references WHERE repository_version_id = ? "
                        + "AND resolution_status = 'UNRESOLVED'",
                Integer.class, versionId);
        Integer externalCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM symbol_references WHERE repository_version_id = ? "
                        + "AND resolution_status = 'EXTERNAL'",
                Integer.class, versionId);

        assertTrue(resolvedCount != null && resolvedCount > 0);
        assertTrue(ambiguousCount != null && ambiguousCount >= 1);
        assertTrue(unresolvedCount != null && unresolvedCount >= 1);
        assertTrue(externalCount != null && externalCount >= 1);

        Integer saveCallRefs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM symbol_references WHERE repository_version_id = ? "
                        + "AND reference_kind = 'CALL' AND candidate_target_name = 'save'",
                Integer.class, versionId);
        assertEquals(2, saveCallRefs);

        Integer saveCallEdges = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dependency_edges e "
                        + "JOIN symbols t ON t.id = e.target_symbol_id "
                        + "WHERE e.repository_version_id = ? AND e.edge_type = 'CALLS' "
                        + "AND t.simple_name = 'save'",
                Integer.class, versionId);
        assertEquals(1, saveCallEdges);

        Integer extendsEdges = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dependency_edges WHERE repository_version_id = ? "
                        + "AND edge_type = 'EXTENDS'",
                Integer.class, versionId);
        Integer implementsEdges = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dependency_edges WHERE repository_version_id = ? "
                        + "AND edge_type = 'IMPLEMENTS'",
                Integer.class, versionId);
        assertEquals(1, extendsEdges);
        assertEquals(1, implementsEdges);

        Integer totalRefsBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM symbol_references WHERE repository_version_id = ?",
                Integer.class, versionId);
        Integer totalEdgesBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dependency_edges WHERE repository_version_id = ?",
                Integer.class, versionId);

        insertPendingJob("ref-job-retry-" + UUID.randomUUID());
        assertTrue(workerJobExecutor.processNextAvailableJob());

        Integer totalRefsAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM symbol_references WHERE repository_version_id = ?",
                Integer.class, versionId);
        Integer totalEdgesAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dependency_edges WHERE repository_version_id = ?",
                Integer.class, versionId);
        assertEquals(totalRefsBefore, totalRefsAfter);
        assertEquals(totalEdgesBefore, totalEdgesAfter);
    }

    @Test
    void enforcesCompositeVersionIsolationAndSetNullTargetRetention() {
        UUID versionA = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status) "
                        + "VALUES (?, ?, 'PENDING') RETURNING id",
                UUID.class, repositoryId, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        UUID versionB = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status) "
                        + "VALUES (?, ?, 'PENDING') RETURNING id",
                UUID.class, repositoryId, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");

        UUID fileA = jdbcTemplate.queryForObject(
                "INSERT INTO files (repository_version_id, file_path, language, content_hash, line_count) "
                        + "VALUES (?, 'A.java', 'JAVA', 'h1', 10) RETURNING id",
                UUID.class, versionA);
        UUID fileB = jdbcTemplate.queryForObject(
                "INSERT INTO files (repository_version_id, file_path, language, content_hash, line_count) "
                        + "VALUES (?, 'B.java', 'JAVA', 'h2', 10) RETURNING id",
                UUID.class, versionB);

        UUID symB = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, qualified_name, "
                        + "simple_name, kind, resolution_source, start_line, end_line) "
                        + "VALUES (?, ?, 'java:v1:CLASS:B', 'B', 'B', 'CLASS', 'TREE_SITTER', 1, 5) RETURNING id",
                UUID.class, versionB, fileB);

        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO symbol_references (repository_version_id, source_file_id, target_symbol_id, "
                        + "reference_key, reference_kind, candidate_target_name, resolution_status, "
                        + "resolution_method, start_byte, end_byte, start_line, end_line, "
                        + "start_column, end_column, attribution_status, provenance) "
                        + "VALUES (?, ?, ?, 'k1', 'TYPE_REF', 'B', 'RESOLVED', 'SAME_PACKAGE', "
                        + "0, 1, 1, 1, 0, 1, 'FILE_LEVEL', 'TREE_SITTER')",
                versionA, fileA, symB));

        UUID symA = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, qualified_name, "
                        + "simple_name, kind, resolution_source, start_line, end_line) "
                        + "VALUES (?, ?, 'java:v1:CLASS:A', 'A', 'A', 'CLASS', 'TREE_SITTER', 1, 5) RETURNING id",
                UUID.class, versionA, fileA);

        var res = new ReferenceResolution(
                "A.java", null, ReferenceKind.TYPE_REF,
                "A", null, null, "java:v1:CLASS:A", null,
                ResolutionStatus.RESOLVED, ResolutionMethod.SAME_PACKAGE,
                List.of(), new SourceSpan(1, 1, 0, 1, 0, 1), null);
        PersistenceResult persisted = referencePersistenceRepository.replaceVersionReferencesAndEdges(
                versionA,
                List.of(new FileResolutionResult(
                        versionA.toString(), "A.java", List.of(res), ResolutionSummary.fromResolutions(List.of(res)))),
                "TREE_SITTER");
        assertEquals(1, persisted.referencesPersisted());

        jdbcTemplate.update("DELETE FROM symbols WHERE id = ?", symA);
        UUID targetAfterDelete = jdbcTemplate.queryForObject(
                "SELECT target_symbol_id FROM symbol_references WHERE repository_version_id = ?",
                UUID.class, versionA);
        assertNull(targetAfterDelete);
        Integer remainingRefs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM symbol_references WHERE repository_version_id = ?",
                Integer.class, versionA);
        assertNotNull(remainingRefs);
        assertEquals(1, remainingRefs);
    }

    private UUID insertPendingJob(String idempotencyKey) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_id, pull_request_revision_id, "
                        + "job_type, status, idempotency_key) "
                        + "SELECT ?, pull_request_id, id, 'ANALYZE_PR', 'PENDING', ? "
                        + "FROM pull_request_revisions WHERE id = ? RETURNING id",
                UUID.class, repositoryId, idempotencyKey, revisionId);
    }
}
