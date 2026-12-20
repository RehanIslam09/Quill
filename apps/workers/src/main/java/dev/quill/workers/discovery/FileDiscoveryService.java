package dev.quill.workers.discovery;

import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.IndexabilityStatus;
import dev.quill.engine.indexer.discovery.RepositoryFileScanner;
import dev.quill.engine.indexer.discovery.RepositoryInventory;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Executes Phase 2B file discovery, classification, hashing, and idempotent DB persistence
 * while the caller holds an active {@link PrWorkspaceLease}.
 */
@Service
public class FileDiscoveryService {

    private static final Logger LOG = LoggerFactory.getLogger(FileDiscoveryService.class);

    private final RepositoryFileScanner fileScanner;
    private final WorkerFileInventoryRepository inventoryRepository;
    private final MeterRegistry meterRegistry;

    public FileDiscoveryService(
            RepositoryFileScanner fileScanner,
            WorkerFileInventoryRepository inventoryRepository,
            MeterRegistry meterRegistry) {
        this.fileScanner = Objects.requireNonNull(fileScanner, "fileScanner must not be null");
        this.inventoryRepository = Objects.requireNonNull(inventoryRepository, "inventoryRepository must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    @Transactional
    public FileDiscoveryResult discoverAndPersist(UUID jobId, PrWorkspaceLease lease) {
        var workspace = lease.workspaceLease().workspace();
        String headSha = lease.result().headSha();

        RepositoryInventory inventory;
        try {
            inventory = fileScanner.scan(workspace.repositoryId(), headSha, workspace.workspaceDirectory());
        } catch (IOException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.IO_ERROR, "Failed scanning repository workspace", ex);
        }

        UUID repositoryVersionId = inventoryRepository.resolveOrCreateRepositoryVersion(
                workspace.repositoryId(), headSha);

        List<DiscoveredFile> indexableFiles = inventory.files().stream()
                .filter(f -> f.indexabilityStatus() == IndexabilityStatus.INDEXABLE)
                .toList();

        inventoryRepository.upsertDiscoveredFiles(repositoryVersionId, indexableFiles);
        inventoryRepository.linkJobRepositoryVersion(jobId, repositoryVersionId);

        meterRegistry.counter("quill.discovery.files.total").increment(inventory.totalDiscovered());
        meterRegistry.counter("quill.discovery.files.indexable").increment(inventory.indexableCount());
        meterRegistry.counter("quill.discovery.files.excluded").increment(inventory.excludedCount());

        LOG.info("Discovered and persisted files repositoryId={} versionId={} total={} indexable={} excluded={} ms={}",
                workspace.repositoryId(), repositoryVersionId,
                inventory.totalDiscovered(), inventory.indexableCount(),
                inventory.excludedCount(), inventory.durationMs());

        return new FileDiscoveryResult(workspace.repositoryId(), repositoryVersionId, headSha, inventory);
    }
}
