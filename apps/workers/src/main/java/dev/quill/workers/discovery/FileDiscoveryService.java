package dev.quill.workers.discovery;

import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.IndexabilityStatus;
import dev.quill.engine.indexer.discovery.RepositoryFileScanner;
import dev.quill.engine.indexer.discovery.RepositoryInventory;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.workers.execution.ConcurrentVersionIndexingException;
import dev.quill.workers.execution.JobOwnershipLostException;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.ReindexMode;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionOutcome;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionResult;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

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

    /**
     * Explicit non-worker/testing helper to scan and persist repository files without worker-lease fencing.
     * Production worker pipelines must invoke {@link #discoverAndPersist(ClaimedWorkerJob, PrWorkspaceLease)}.
     */
    public FileDiscoveryResult discoverAndPersistUnfencedForTesting(UUID jobId, PrWorkspaceLease lease) {
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(lease, "lease must not be null");
        var workspace = lease.workspaceLease().workspace();
        String headSha = lease.result().headSha();
        VersionAcquisitionResult acquisition = inventoryRepository.acquireOrReuseVersionUnfencedForTesting(
                workspace.repositoryId(), headSha, jobId);
        if (!acquisition.shouldIndex()) {
            RepositoryInventory emptyInventory = new RepositoryInventory(
                    workspace.repositoryId(), headSha, List.of(), 0, 0, 0, 0L);
            return new FileDiscoveryResult(
                    workspace.repositoryId(),
                    acquisition.repositoryVersionId(),
                    headSha,
                    emptyInventory,
                    true,
                    acquisition.currentStatus());
        }
        RepositoryInventory inventory = scanWorkspace(
                workspace.repositoryId(), headSha, workspace.workspaceDirectory());
        List<DiscoveredFile> indexableFiles = inventory.files().stream()
                .filter(f -> f.indexabilityStatus() == IndexabilityStatus.INDEXABLE)
                .toList();
        inventoryRepository.upsertDiscoveredFilesUnfencedForTesting(acquisition.repositoryVersionId(), indexableFiles);
        return new FileDiscoveryResult(
                workspace.repositoryId(),
                acquisition.repositoryVersionId(),
                headSha,
                inventory,
                false,
                "INDEXING");
    }

    public FileDiscoveryResult discoverAndPersist(ClaimedWorkerJob job, PrWorkspaceLease lease) {
        Objects.requireNonNull(job, "job must not be null");
        Objects.requireNonNull(lease, "lease must not be null");
        if (job.workerId() == null || job.workerId().isBlank()) {
            throw new JobOwnershipLostException(
                    "Worker discovery requires non-blank workerId for jobId=" + job.id());
        }
        var workspace = lease.workspaceLease().workspace();
        String headSha = lease.result().headSha();
        VersionFencingContext fencing = job.toFencingContext();

        VersionAcquisitionResult acquisition = inventoryRepository.acquireOrReuseVersionForIndexing(
                workspace.repositoryId(), headSha, fencing, ReindexMode.NORMAL_REUSE);
        if (acquisition.outcome() == VersionAcquisitionOutcome.CONCURRENT_INDEXING_IN_PROGRESS) {
            throw new ConcurrentVersionIndexingException(
                    acquisition.repositoryVersionId(),
                    acquisition.activeOwnerJobId(),
                    "Concurrent indexing already in progress for repositoryVersionId="
                            + acquisition.repositoryVersionId());
        }
        if (!acquisition.shouldIndex()) {
            meterRegistry.counter("quill.discovery.version.reused", "status", acquisition.currentStatus())
                    .increment();
            LOG.info("Reusing existing repository version repositoryId={} versionId={} commitSha={} status={}",
                    workspace.repositoryId(), acquisition.repositoryVersionId(), headSha,
                    acquisition.currentStatus());
            RepositoryInventory emptyInventory = new RepositoryInventory(
                    workspace.repositoryId(), headSha, List.of(), 0, 0, 0, 0L);
            return new FileDiscoveryResult(
                    workspace.repositoryId(),
                    acquisition.repositoryVersionId(),
                    headSha,
                    emptyInventory,
                    true,
                    acquisition.currentStatus());
        }

        RepositoryInventory inventory = scanWorkspace(
                workspace.repositoryId(), headSha, workspace.workspaceDirectory());

        List<DiscoveredFile> indexableFiles = inventory.files().stream()
                .filter(f -> f.indexabilityStatus() == IndexabilityStatus.INDEXABLE)
                .toList();

        inventoryRepository.upsertDiscoveredFiles(acquisition.repositoryVersionId(), indexableFiles, fencing);

        meterRegistry.counter("quill.discovery.files.total").increment(inventory.totalDiscovered());
        meterRegistry.counter("quill.discovery.files.indexable").increment(inventory.indexableCount());
        meterRegistry.counter("quill.discovery.files.excluded").increment(inventory.excludedCount());

        LOG.info("Discovered and persisted files repositoryId={} versionId={} total={} indexable={} excluded={} ms={}",
                workspace.repositoryId(), acquisition.repositoryVersionId(),
                inventory.totalDiscovered(), inventory.indexableCount(),
                inventory.excludedCount(), inventory.durationMs());

        return new FileDiscoveryResult(
                workspace.repositoryId(),
                acquisition.repositoryVersionId(),
                headSha,
                inventory,
                false,
                "INDEXING");
    }

    private RepositoryInventory scanWorkspace(
            UUID repositoryId,
            String headSha,
            java.nio.file.Path workspaceDirectory) {
        try {
            return fileScanner.scan(repositoryId, headSha, workspaceDirectory);
        } catch (IOException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.IO_ERROR, "Failed scanning repository workspace", ex);
        }
    }
}
