package dev.quill.backend.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.backend.AbstractPostgresIntegrationTest;
import dev.quill.backend.persistence.jdbc.CodeIntelligenceJdbcRepository;
import dev.quill.backend.persistence.jdbc.CodeIntelligenceJdbcRepository.CodeChunkRow;
import dev.quill.backend.persistence.jdbc.CodeIntelligenceJdbcRepository.DependencyEdgeRow;
import dev.quill.backend.persistence.jdbc.CodeIntelligenceJdbcRepository.FileRow;
import dev.quill.backend.persistence.jdbc.CodeIntelligenceJdbcRepository.SymbolRow;
import dev.quill.backend.persistence.jdbc.EmbeddingJdbcRepository;
import dev.quill.backend.persistence.jpa.entity.GitHubInstallationEntity;
import dev.quill.backend.persistence.jpa.entity.PullRequestEntity;
import dev.quill.backend.persistence.jpa.entity.PullRequestRevisionEntity;
import dev.quill.backend.persistence.jpa.entity.RepositoryEntity;
import dev.quill.backend.persistence.jpa.entity.UserEntity;
import dev.quill.backend.persistence.jpa.repository.GitHubInstallationJpaRepository;
import dev.quill.backend.persistence.jpa.repository.PullRequestJpaRepository;
import dev.quill.backend.persistence.jpa.repository.PullRequestRevisionJpaRepository;
import dev.quill.backend.persistence.jpa.repository.RepositoryJpaRepository;
import dev.quill.backend.persistence.jpa.repository.UserJpaRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests for JPA domain aggregates, JDBC bulk inserts, embedding model rollout/cutover,
 * cross-snapshot copy-forward, and pgvector cosine similarity search.
 */
@SpringBootTest
@ActiveProfiles("test")
class EmbeddingAndCodePersistenceIT extends AbstractPostgresIntegrationTest {

    @Autowired
    private UserJpaRepository userJpaRepository;

    @Autowired
    private GitHubInstallationJpaRepository installationJpaRepository;

    @Autowired
    private RepositoryJpaRepository repositoryJpaRepository;

    @Autowired
    private PullRequestJpaRepository pullRequestJpaRepository;

    @Autowired
    private PullRequestRevisionJpaRepository revisionJpaRepository;

    @Autowired
    private CodeIntelligenceJdbcRepository codeRepository;

    @Autowired
    private EmbeddingJdbcRepository embeddingRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldPersistJpaAggregatesBulkCodeIntelligenceAndVectorSearch() {
        var user = userJpaRepository.save(new UserEntity(40001L, "emb-user", "emb@quill.dev"));
        var inst = installationJpaRepository.save(
                new GitHubInstallationEntity(40002L, user.getId(), "quill-org", "ORGANIZATION", "ACTIVE"));
        var repo = repositoryJpaRepository.save(new RepositoryEntity(
                inst.getId(), 40003L, "quill-org", "core", "quill-org/core", "main", "Java", true, "ACTIVE"));
        var pr = pullRequestJpaRepository.save(
                new PullRequestEntity(repo.getId(), 42, "Fix order", "emb-user", "main", "fix", "OPEN"));
        var rev = revisionJpaRepository.save(
                new PullRequestRevisionEntity(pr.getId(), repo.getId(), 1, "base0", "head0"));
        pr.setLatestRevisionId(rev.getId());
        pullRequestJpaRepository.save(pr);

        UUID v1 = codeRepository.createRepositoryVersion(repo.getId(), "sha-v1", "READY");
        UUID fileId = UUID.randomUUID();
        codeRepository.batchInsertFiles(List.of(
                new FileRow(fileId, v1, "src/OrderService.java", "java", "fhash1", 100, false)));

        UUID classId = UUID.randomUUID();
        UUID methodId = UUID.randomUUID();
        codeRepository.batchInsertSymbols(List.of(
                new SymbolRow(classId, v1, fileId, null, "scip-cls", "dev.quill.OrderService",
                        "OrderService", "CLASS", "SCIP", 1, 90, false),
                new SymbolRow(methodId, v1, fileId, classId, "scip-m", "dev.quill.OrderService#create",
                        "create", "METHOD", "SCIP", 10, 30, false)));

        codeRepository.batchInsertEdges(List.of(
                new DependencyEdgeRow(v1, methodId, classId, "DEPENDS_ON", "SCIP", 1.0f, 1.0f)));

        UUID chunk1 = UUID.randomUUID();
        UUID chunk2 = UUID.randomUUID();
        codeRepository.batchInsertChunks(List.of(
                new CodeChunkRow(chunk1, v1, fileId, methodId, 0, "void create() {}",
                        "OrderService create", "unchanged-hash", 4, 10, 20),
                new CodeChunkRow(chunk2, v1, fileId, classId, 1, "class OrderService {}",
                        "OrderService class", "other-hash", 4, 1, 9)));

        // Register and activate initial 3-dim model (tests dimension flexibility)
        UUID modelV1 = embeddingRepository.registerModel("openai", "text-test", "v1", 3);
        embeddingRepository.markChunkIndexed(v1, chunk1, modelV1, 3, new float[] {1.0f, 0.0f, 0.0f});
        embeddingRepository.markChunkIndexed(v1, chunk2, modelV1, 3, new float[] {0.0f, 1.0f, 0.0f});
        embeddingRepository.activateModel(modelV1);
        assertEquals(modelV1, embeddingRepository.findActiveModel().orElseThrow().id());

        // Coexist with a new BUILDING model; failed chunks do not break active model
        UUID modelV2 = embeddingRepository.registerModel("openai", "text-test", "v2", 3);
        embeddingRepository.markChunkFailed(v1, chunk2, modelV2, 3, "rate limit");
        assertEquals(modelV1, embeddingRepository.findActiveModel().orElseThrow().id());

        // Attempting to have two ACTIVE rows directly fails single-active constraint
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "UPDATE embedding_models SET status = 'ACTIVE' WHERE id = ?", modelV2));

        // Complete v2 and atomically cut over
        embeddingRepository.markChunkIndexed(v1, chunk1, modelV2, 3, new float[] {1.0f, 0.0f, 0.0f});
        embeddingRepository.markChunkIndexed(v1, chunk2, modelV2, 3, new float[] {0.0f, 1.0f, 0.0f});
        embeddingRepository.activateModel(modelV2);
        assertEquals(modelV2, embeddingRepository.findActiveModel().orElseThrow().id());

        // Cross-snapshot copy-forward reuses unchanged content_hash without re-embedding
        UUID v2 = codeRepository.createRepositoryVersion(repo.getId(), "sha-v2", "READY");
        UUID v2File = UUID.randomUUID();
        UUID v2Chunk = UUID.randomUUID();
        codeRepository.batchInsertFiles(List.of(
                new FileRow(v2File, v2, "src/OrderService.java", "java", "fhash1", 100, false)));
        codeRepository.batchInsertChunks(List.of(
                new CodeChunkRow(v2Chunk, v2, v2File, null, 0, "void create() {}",
                        "OrderService create", "unchanged-hash", 4, 10, 20)));

        int copied = embeddingRepository.copyForwardByContentHash(v2, modelV2);
        assertEquals(1, copied);

        // Vector similarity query returns closest match
        var matches = embeddingRepository.searchSimilar(v2, modelV2, 3, new float[] {1.0f, 0.0f, 0.0f}, 5);
        assertEquals(1, matches.size());
        assertEquals(v2Chunk, matches.get(0).chunkId());
        assertTrue(matches.get(0).similarity() > 0.99);
    }
}
