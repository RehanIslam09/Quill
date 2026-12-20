package dev.quill.workers.resolution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.quill.engine.graph.model.DependencyEdgeType;
import dev.quill.engine.graph.resolution.ReferenceResolution;
import dev.quill.engine.graph.resolution.ResolutionMethod;
import dev.quill.engine.graph.resolution.ResolutionStatus;
import dev.quill.engine.indexer.ast.SourceSpan;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import dev.quill.workers.persistence.WorkerReferencePersistenceRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReferenceKeyAndEdgeMappingTest {

    @Test
    void generatesDeterministicUniqueKeysAndDisambiguatesIdenticalSpans() {
        UUID versionId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        var span = new SourceSpan(10, 10, 4, 15, 120, 131);
        var res = new ReferenceResolution(
                "src/main/java/com/example/UserService.java",
                "java:v1:METHOD:com.example.UserService#find(String)",
                ReferenceKind.CALL,
                "findById",
                "repository",
                1,
                "java:v1:METHOD:com.example.UserRepository#findById(String)",
                null,
                ResolutionStatus.RESOLVED,
                ResolutionMethod.RECEIVER_FIELD_TYPE_LOOKUP,
                List.of(),
                span,
                null);

        var gen1 = new ReferenceKeyGenerator();
        var gen2 = new ReferenceKeyGenerator();

        String k1 = gen1.nextKey(versionId, res);
        String k2 = gen2.nextKey(versionId, res);
        assertEquals(64, k1.length());
        assertEquals(k1, k2);

        // Second identical-coordinate occurrence in same run gets a distinct key
        String kDuplicateSpan = gen1.nextKey(versionId, res);
        assertNotEquals(k1, kDuplicateSpan);
    }

    @Test
    void mapsReferenceKindsToExpectedDependencyEdgeTypesConservatively() throws Exception {
        var method = WorkerReferencePersistenceRepository.class
                .getDeclaredMethod("mapEdgeType", ReferenceKind.class);
        method.setAccessible(true);

        assertEquals(DependencyEdgeType.CALLS, method.invoke(null, ReferenceKind.CALL));
        assertEquals(DependencyEdgeType.CALLS, method.invoke(null, ReferenceKind.CONSTRUCTOR_CALL));
        assertEquals(DependencyEdgeType.CALLS, method.invoke(null, ReferenceKind.METHOD_REF));
        assertEquals(DependencyEdgeType.EXTENDS, method.invoke(null, ReferenceKind.EXTENDS));
        assertEquals(DependencyEdgeType.IMPLEMENTS, method.invoke(null, ReferenceKind.IMPLEMENTS));
        assertEquals(DependencyEdgeType.DEPENDS_ON, method.invoke(null, ReferenceKind.TYPE_REF));
        assertEquals(DependencyEdgeType.DEPENDS_ON, method.invoke(null, ReferenceKind.ANNOTATION));
        assertEquals(DependencyEdgeType.DEPENDS_ON, method.invoke(null, ReferenceKind.THROWS));
        assertEquals(DependencyEdgeType.DEPENDS_ON, method.invoke(null, ReferenceKind.FIELD_ACCESS));
        assertNull(method.invoke(null, ReferenceKind.IMPORT));
    }
}
