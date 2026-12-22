package dev.quill.workers.resolution;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.quill.workers.execution.JobOwnershipLostException;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerReferencePersistenceRepository;
import dev.quill.workers.persistence.WorkerSymbolPersistenceRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WorkerReferenceResolutionServiceTest {

    @Test
    void shouldRejectStaleWorkerBeforeLoadingSymbolsOrRunningResolution() {
        WorkerSymbolPersistenceRepository symbolRepository = mock(WorkerSymbolPersistenceRepository.class);
        WorkerReferencePersistenceRepository referenceRepository = mock(WorkerReferencePersistenceRepository.class);
        WorkerFileInventoryRepository inventoryRepository = mock(WorkerFileInventoryRepository.class);

        UUID repoId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        var fencing = new VersionFencingContext(UUID.randomUUID(), "stale-worker", 1);

        doThrow(new JobOwnershipLostException("stale lease"))
                .when(inventoryRepository).verifyOwnershipBeforeResolution(versionId, fencing);

        var service = new WorkerReferenceResolutionService(
                symbolRepository, referenceRepository, inventoryRepository, new SimpleMeterRegistry());

        assertThatThrownBy(() -> service.resolveAndPersist(repoId, versionId, List.of(), fencing))
                .isInstanceOf(JobOwnershipLostException.class);

        verify(symbolRepository, never()).loadVersionSymbols(any(), any());
        verify(referenceRepository, never()).replaceVersionReferencesAndEdges(any(), any(), any(), any());
    }
}
