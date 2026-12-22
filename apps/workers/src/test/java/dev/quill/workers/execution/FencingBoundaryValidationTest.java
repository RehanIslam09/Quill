package dev.quill.workers.execution;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.quill.engine.indexer.ast.BatchJavaParseResult;
import dev.quill.engine.indexer.ast.JavaAstExtractionContext;
import dev.quill.engine.indexer.discovery.RepositoryFileScanner;
import dev.quill.engine.indexer.symbol.AstToSemanticSymbolMapper;
import dev.quill.workers.discovery.FileDiscoveryService;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.ReindexMode;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerSymbolPersistenceRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class FencingBoundaryValidationTest {

    @Test
    void shouldRejectNullOrBlankWorkerIdInFileDiscoveryService() {
        RepositoryFileScanner scanner = mock(RepositoryFileScanner.class);
        WorkerFileInventoryRepository inventoryRepo = mock(WorkerFileInventoryRepository.class);
        PrWorkspaceLease lease = mock(PrWorkspaceLease.class);
        var service = new FileDiscoveryService(scanner, inventoryRepo, new SimpleMeterRegistry());

        var nullWorkerJob = new ClaimedWorkerJob(
                UUID.randomUUID(), UUID.randomUUID(), "ANALYZE_PR", "a".repeat(40), null, 1, 3, false, null);
        var blankWorkerJob = new ClaimedWorkerJob(
                UUID.randomUUID(), UUID.randomUUID(), "ANALYZE_PR", "a".repeat(40), null, 1, 3, false, "   ");

        assertThatThrownBy(() -> service.discoverAndPersist(nullWorkerJob, lease))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThatThrownBy(() -> service.discoverAndPersist(blankWorkerJob, lease))
                .isInstanceOf(JobOwnershipLostException.class);

        verifyNoInteractions(inventoryRepo, scanner);
    }

    @Test
    void shouldRejectNullOrInvalidFencingInWorkerFileInventoryRepository() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        var repo = new WorkerFileInventoryRepository(jdbcTemplate);
        UUID versionId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();

        assertThatThrownBy(() -> repo.assertFencedOwnership(versionId, null))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThatThrownBy(() -> repo.assertFencedOwnership(
                versionId, new VersionFencingContext(UUID.randomUUID(), null, 1)))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThatThrownBy(() -> repo.assertFencedOwnership(
                versionId, new VersionFencingContext(UUID.randomUUID(), " ", 1)))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThatThrownBy(() -> repo.acquireOrReuseVersionForIndexing(
                repoId, "a".repeat(40), new VersionFencingContext(UUID.randomUUID(), null, 1), ReindexMode.NORMAL_REUSE))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThatThrownBy(() -> repo.acquireExistingVersionForIndexing(
                versionId, new VersionFencingContext(UUID.randomUUID(), "", 1), ReindexMode.NORMAL_REUSE))
                .isInstanceOf(JobOwnershipLostException.class);

        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void shouldRejectUnfencedPersistingAstChunkConsumerCall() {
        var consumer = new dev.quill.workers.symbol.PersistingJavaAstChunkConsumer(
                mock(AstToSemanticSymbolMapper.class),
                mock(WorkerSymbolPersistenceRepository.class),
                new SimpleMeterRegistry());

        assertThatThrownBy(() -> consumer.accept(
                mock(JavaAstExtractionContext.class),
                mock(BatchJavaParseResult.class)))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
