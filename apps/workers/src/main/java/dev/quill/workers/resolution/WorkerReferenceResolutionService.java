package dev.quill.workers.resolution;

import dev.quill.engine.graph.resolution.DeterministicReferenceResolver;
import dev.quill.engine.graph.resolution.FileResolutionResult;
import dev.quill.engine.graph.resolution.ReferenceResolution;
import dev.quill.engine.graph.resolution.ResolutionSummary;
import dev.quill.engine.graph.resolution.VersionSymbolIndex;
import dev.quill.engine.graph.resolution.VersionedSymbol;
import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerReferencePersistenceRepository;
import dev.quill.workers.persistence.WorkerReferencePersistenceRepository.PersistenceResult;
import dev.quill.workers.persistence.WorkerSymbolPersistenceRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Worker-side service that verifies active worker ownership, builds the version-scoped
 * {@link VersionSymbolIndex}, runs {@link DeterministicReferenceResolver}, persists
 * {@code symbol_references} and {@code dependency_edges}, and records bounded metrics.
 */
@Service
public class WorkerReferenceResolutionService {

    private static final Logger LOG = LoggerFactory.getLogger(WorkerReferenceResolutionService.class);

    private final WorkerSymbolPersistenceRepository symbolRepository;
    private final WorkerReferencePersistenceRepository referenceRepository;
    private final WorkerFileInventoryRepository inventoryRepository;
    private final DeterministicReferenceResolver resolver;
    private final MeterRegistry meterRegistry;

    @Autowired
    public WorkerReferenceResolutionService(
            WorkerSymbolPersistenceRepository symbolRepository,
            WorkerReferencePersistenceRepository referenceRepository,
            WorkerFileInventoryRepository inventoryRepository,
            MeterRegistry meterRegistry) {
        this.symbolRepository = Objects.requireNonNull(symbolRepository, "symbolRepository must not be null");
        this.referenceRepository = Objects.requireNonNull(
                referenceRepository, "referenceRepository must not be null");
        this.inventoryRepository = Objects.requireNonNull(
                inventoryRepository, "inventoryRepository must not be null");
        this.resolver = new DeterministicReferenceResolver();
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    public ResolutionOutcome resolveAndPersist(
            UUID repositoryId,
            UUID repositoryVersionId,
            List<ExtractedFileReferences> extractedFiles,
            VersionFencingContext fencing) {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(extractedFiles, "extractedFiles must not be null");
        Objects.requireNonNull(fencing, "fencing must not be null");

        inventoryRepository.verifyOwnershipBeforeResolution(repositoryVersionId, fencing);

        Timer.Sample resolutionTimer = Timer.start(meterRegistry);
        List<VersionedSymbol> symbols = symbolRepository.loadVersionSymbols(repositoryVersionId, repositoryId);
        VersionSymbolIndex index = VersionSymbolIndex.build(
                repositoryId.toString(), repositoryVersionId.toString(), symbols);
        List<FileResolutionResult> results = resolver.resolveAll(index, extractedFiles);
        resolutionTimer.stop(meterRegistry.timer("quill.reference.resolution.duration"));

        Timer.Sample persistenceTimer = Timer.start(meterRegistry);
        PersistenceResult persistenceResult = referenceRepository.replaceVersionReferencesAndEdges(
                repositoryVersionId, results, "TREE_SITTER", fencing);
        persistenceTimer.stop(meterRegistry.timer("quill.reference.persistence.duration"));

        List<ReferenceResolution> allResolutions = new ArrayList<>();
        for (FileResolutionResult fr : results) {
            allResolutions.addAll(fr.resolutions());
        }
        ResolutionSummary summary = ResolutionSummary.fromResolutions(allResolutions);

        recordMetrics(summary, persistenceResult);

        LOG.info("Resolved and persisted references versionId={} total={} resolved={} unresolved={} "
                        + "ambiguous={} external={} unsupported={} edgesPersisted={}",
                repositoryVersionId, summary.totalReferences(), summary.resolvedCount(),
                summary.unresolvedCount(), summary.ambiguousCount(), summary.externalCount(),
                summary.unsupportedCount(), persistenceResult.edgesPersisted());

        return new ResolutionOutcome(summary, persistenceResult);
    }

    private void recordMetrics(ResolutionSummary summary, PersistenceResult persistenceResult) {
        if (summary.totalReferences() > 0) {
            meterRegistry.counter("quill.reference.candidates.total").increment(summary.totalReferences());
        }
        if (summary.resolvedCount() > 0) {
            meterRegistry.counter("quill.reference.resolved").increment(summary.resolvedCount());
        }
        if (summary.unresolvedCount() > 0) {
            meterRegistry.counter("quill.reference.unresolved").increment(summary.unresolvedCount());
        }
        if (summary.ambiguousCount() > 0) {
            meterRegistry.counter("quill.reference.ambiguous").increment(summary.ambiguousCount());
        }
        if (summary.externalCount() > 0) {
            meterRegistry.counter("quill.reference.external").increment(summary.externalCount());
        }
        if (summary.unsupportedCount() > 0) {
            meterRegistry.counter("quill.reference.unsupported").increment(summary.unsupportedCount());
        }
        if (persistenceResult.edgesPersisted() > 0) {
            meterRegistry.counter("quill.dependency.edges.persisted").increment(persistenceResult.edgesPersisted());
        }
    }

    public record ResolutionOutcome(ResolutionSummary summary, PersistenceResult persistenceResult) {
    }
}
