package dev.quill.workers.persistence;

import dev.quill.engine.graph.model.DependencyEdgeType;
import dev.quill.engine.graph.resolution.FileResolutionResult;
import dev.quill.engine.graph.resolution.ReferenceResolution;
import dev.quill.engine.graph.resolution.ResolutionMethod;
import dev.quill.engine.graph.resolution.ResolutionStatus;
import dev.quill.engine.indexer.ast.reference.AttributionStatus;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.resolution.ReferenceKeyGenerator;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional batch JDBC persistence for version-scoped {@code symbol_references}
 * and deduplicated internal {@code dependency_edges}.
 */
@Repository
public class WorkerReferencePersistenceRepository {

    public record PersistenceResult(
            int referencesPersisted,
            int staleReferencesDeleted,
            int edgesPersisted,
            int staleEdgesDeleted) {
    }

    private record PendingReference(
            String referenceKey,
            UUID sourceFileId,
            UUID sourceSymbolId,
            UUID targetSymbolId,
            AttributionStatus attributionStatus,
            ReferenceResolution resolution) {
    }

    private record EdgeKey(UUID sourceSymbolId, UUID targetSymbolId, DependencyEdgeType edgeType) {
    }

    private record PendingEdge(
            UUID sourceSymbolId,
            UUID targetSymbolId,
            DependencyEdgeType edgeType,
            double confidence) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final WorkerFileInventoryRepository inventoryRepository;

    public WorkerReferencePersistenceRepository(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new WorkerFileInventoryRepository(jdbcTemplate));
    }

    @Autowired
    public WorkerReferencePersistenceRepository(
            JdbcTemplate jdbcTemplate,
            WorkerFileInventoryRepository inventoryRepository) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.inventoryRepository = Objects.requireNonNull(
                inventoryRepository, "inventoryRepository must not be null");
    }

    /**
     * Test-only unfenced reference/edge persistence helper.
     * Production worker paths must invoke
     * {@link #replaceVersionReferencesAndEdges(UUID, List, String, VersionFencingContext)}.
     */
    @Transactional
    public PersistenceResult replaceVersionReferencesAndEdges(
            UUID repositoryVersionId,
            List<FileResolutionResult> fileResolutions,
            String provenance) {
        return replaceVersionReferencesAndEdgesInternal(repositoryVersionId, fileResolutions, provenance);
    }

    @Transactional
    public PersistenceResult replaceVersionReferencesAndEdges(
            UUID repositoryVersionId,
            List<FileResolutionResult> fileResolutions,
            String provenance,
            VersionFencingContext fencing) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        inventoryRepository.assertFencedOwnership(repositoryVersionId, fencing);
        return replaceVersionReferencesAndEdgesInternal(repositoryVersionId, fileResolutions, provenance);
    }

    private PersistenceResult replaceVersionReferencesAndEdgesInternal(
            UUID repositoryVersionId,
            List<FileResolutionResult> fileResolutions,
            String provenance) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(fileResolutions, "fileResolutions must not be null");
        Objects.requireNonNull(provenance, "provenance must not be null");

        Map<String, UUID> fileIdsByPath = loadFileIds(repositoryVersionId);
        Map<String, UUID> symbolIdsByKey = loadSymbolIds(repositoryVersionId);

        var keyGenerator = new ReferenceKeyGenerator();
        List<PendingReference> pendingRefs = new ArrayList<>();
        List<String> activeRefKeys = new ArrayList<>();
        Map<EdgeKey, PendingEdge> dedupEdges = new LinkedHashMap<>();

        for (FileResolutionResult fileRes : fileResolutions) {
            UUID sourceFileId = fileIdsByPath.get(fileRes.filePath());
            if (sourceFileId == null) {
                throw new IllegalStateException(
                        "File not registered in repositoryVersionId=" + repositoryVersionId
                                + " path=" + fileRes.filePath());
            }
            for (ReferenceResolution res : fileRes.resolutions()) {
                String refKey = keyGenerator.nextKey(repositoryVersionId, res);
                UUID sourceSymbolId = res.sourceSymbolKey() == null
                        ? null
                        : symbolIdsByKey.get(res.sourceSymbolKey());
                AttributionStatus attrStatus = resolveAttributionStatus(res, sourceSymbolId);
                UUID targetSymbolId = res.status() == ResolutionStatus.RESOLVED
                        && res.resolvedTargetSymbolKey() != null
                        ? symbolIdsByKey.get(res.resolvedTargetSymbolKey())
                        : null;

                pendingRefs.add(new PendingReference(
                        refKey, sourceFileId, sourceSymbolId, targetSymbolId, attrStatus, res));
                activeRefKeys.add(refKey);

                if (res.status() == ResolutionStatus.RESOLVED
                        && sourceSymbolId != null
                        && targetSymbolId != null
                        && !sourceSymbolId.equals(targetSymbolId)) {
                    DependencyEdgeType edgeType = mapEdgeType(res.referenceKind());
                    if (edgeType != null) {
                        double confidence = mapConfidence(res.resolutionMethod());
                        EdgeKey edgeKey = new EdgeKey(sourceSymbolId, targetSymbolId, edgeType);
                        dedupEdges.merge(
                                edgeKey,
                                new PendingEdge(sourceSymbolId, targetSymbolId, edgeType, confidence),
                                (a, b) -> a.confidence() >= b.confidence() ? a : b);
                    }
                }
            }
        }

        batchUpsertReferences(repositoryVersionId, pendingRefs, provenance);
        int staleRefsDeleted = deleteStaleReferences(repositoryVersionId, activeRefKeys);

        List<PendingEdge> pendingEdges = new ArrayList<>(dedupEdges.values());
        batchUpsertEdges(repositoryVersionId, pendingEdges, provenance);
        int staleEdgesDeleted = deleteStaleEdges(repositoryVersionId, dedupEdges, provenance);

        return new PersistenceResult(
                pendingRefs.size(),
                staleRefsDeleted,
                pendingEdges.size(),
                staleEdgesDeleted);
    }

    private static AttributionStatus resolveAttributionStatus(
            ReferenceResolution res, UUID sourceSymbolId) {
        if (sourceSymbolId != null) {
            return AttributionStatus.ATTRIBUTED;
        }
        if (res.referenceKind() == ReferenceKind.IMPORT) {
            return AttributionStatus.FILE_LEVEL;
        }
        return AttributionStatus.UNATTRIBUTED_OTHER;
    }

    static DependencyEdgeType mapEdgeType(ReferenceKind kind) {
        return switch (kind) {
            case CALL, CONSTRUCTOR_CALL, METHOD_REF -> DependencyEdgeType.CALLS;
            case EXTENDS -> DependencyEdgeType.EXTENDS;
            case IMPLEMENTS -> DependencyEdgeType.IMPLEMENTS;
            case TYPE_REF, ANNOTATION, THROWS, FIELD_ACCESS -> DependencyEdgeType.DEPENDS_ON;
            case IMPORT -> null;
        };
    }

    static double mapConfidence(ResolutionMethod method) {
        return switch (method) {
            case FULLY_QUALIFIED_NAME, EXPLICIT_IMPORT, SAME_PACKAGE, ENCLOSING_TYPE, STATIC_IMPORT -> 0.95;
            case CONSTRUCTOR_LOOKUP, MEMBER_LOOKUP, RECEIVER_FIELD_TYPE_LOOKUP -> 0.85;
            case WILDCARD_IMPORT, INHERITANCE_LOOKUP -> 0.75;
            default -> 0.50;
        };
    }

    private void batchUpsertReferences(
            UUID repositoryVersionId,
            List<PendingReference> refs,
            String provenance) {
        if (refs.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO symbol_references (
                    repository_version_id, source_file_id, source_symbol_id, target_symbol_id,
                    reference_key, reference_kind, candidate_target_name, qualifier, arity,
                    resolution_status, resolution_method, candidate_target_symbol_keys,
                    external_fqn, diagnostic_code, start_byte, end_byte, start_line, end_line,
                    start_column, end_column, attribution_status, provenance
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (repository_version_id, reference_key) DO UPDATE
                SET source_file_id = EXCLUDED.source_file_id,
                    source_symbol_id = EXCLUDED.source_symbol_id,
                    target_symbol_id = EXCLUDED.target_symbol_id,
                    reference_kind = EXCLUDED.reference_kind,
                    candidate_target_name = EXCLUDED.candidate_target_name,
                    qualifier = EXCLUDED.qualifier,
                    arity = EXCLUDED.arity,
                    resolution_status = EXCLUDED.resolution_status,
                    resolution_method = EXCLUDED.resolution_method,
                    candidate_target_symbol_keys = EXCLUDED.candidate_target_symbol_keys,
                    external_fqn = EXCLUDED.external_fqn,
                    diagnostic_code = EXCLUDED.diagnostic_code,
                    start_byte = EXCLUDED.start_byte,
                    end_byte = EXCLUDED.end_byte,
                    start_line = EXCLUDED.start_line,
                    end_line = EXCLUDED.end_line,
                    start_column = EXCLUDED.start_column,
                    end_column = EXCLUDED.end_column,
                    attribution_status = EXCLUDED.attribution_status,
                    provenance = EXCLUDED.provenance,
                    updated_at = now()
                """;
        jdbcTemplate.batchUpdate(sql, refs, 500, (ps, item) -> {
            ReferenceResolution r = item.resolution();
            Connection con = ps.getConnection();
            ps.setObject(1, repositoryVersionId);
            ps.setObject(2, item.sourceFileId());
            if (item.sourceSymbolId() != null) {
                ps.setObject(3, item.sourceSymbolId());
            } else {
                ps.setNull(3, Types.OTHER);
            }
            if (item.targetSymbolId() != null) {
                ps.setObject(4, item.targetSymbolId());
            } else {
                ps.setNull(4, Types.OTHER);
            }
            ps.setString(5, item.referenceKey());
            ps.setString(6, r.referenceKind().name());
            ps.setString(7, r.candidateTargetName());
            ps.setString(8, r.qualifierName());
            if (r.arity() != null) {
                ps.setInt(9, r.arity());
            } else {
                ps.setNull(9, Types.INTEGER);
            }
            ps.setString(10, r.status().name());
            ps.setString(11, r.resolutionMethod().name());
            ps.setArray(12, toSqlTextArray(con, r.candidateTargetSymbolKeys()));
            ps.setString(13, r.externalFqn());
            ps.setString(14, r.diagnosticCode());
            ps.setInt(15, r.sourceSpan().startByte());
            ps.setInt(16, r.sourceSpan().endByte());
            ps.setInt(17, r.sourceSpan().startLine());
            ps.setInt(18, r.sourceSpan().endLine());
            ps.setInt(19, r.sourceSpan().startColumn());
            ps.setInt(20, r.sourceSpan().endColumn());
            ps.setString(21, item.attributionStatus().name());
            ps.setString(22, provenance);
        });
    }

    private int deleteStaleReferences(UUID repositoryVersionId, List<String> activeRefKeys) {
        if (activeRefKeys.isEmpty()) {
            return jdbcTemplate.update(
                    "DELETE FROM symbol_references WHERE repository_version_id = ?",
                    repositoryVersionId);
        }
        String[] keys = activeRefKeys.toArray(String[]::new);
        return jdbcTemplate.update(con -> {
            var ps = con.prepareStatement(
                    "DELETE FROM symbol_references WHERE repository_version_id = ? "
                            + "AND NOT (reference_key = ANY(?))");
            ps.setObject(1, repositoryVersionId);
            ps.setArray(2, con.createArrayOf("text", keys));
            return ps;
        });
    }

    private void batchUpsertEdges(
            UUID repositoryVersionId,
            List<PendingEdge> edges,
            String provenance) {
        if (edges.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO dependency_edges (
                    repository_version_id, source_symbol_id, target_symbol_id,
                    edge_type, provenance, confidence, weight
                )
                VALUES (?, ?, ?, ?, ?, ?, 1.0)
                ON CONFLICT (repository_version_id, source_symbol_id, target_symbol_id, edge_type) DO UPDATE
                SET provenance = EXCLUDED.provenance,
                    confidence = EXCLUDED.confidence,
                    weight = EXCLUDED.weight
                """;
        jdbcTemplate.batchUpdate(sql, edges, 500, (ps, edge) -> {
            ps.setObject(1, repositoryVersionId);
            ps.setObject(2, edge.sourceSymbolId());
            ps.setObject(3, edge.targetSymbolId());
            ps.setString(4, edge.edgeType().name());
            ps.setString(5, provenance);
            ps.setFloat(6, (float) edge.confidence());
        });
    }

    private int deleteStaleEdges(
            UUID repositoryVersionId,
            Map<EdgeKey, PendingEdge> activeEdges,
            String provenance) {
        List<UUID> staleIds = new ArrayList<>();
        jdbcTemplate.query(
                "SELECT id, source_symbol_id, target_symbol_id, edge_type "
                        + "FROM dependency_edges WHERE repository_version_id = ? AND provenance = ?",
                rs -> {
                    UUID id = rs.getObject("id", UUID.class);
                    EdgeKey key = new EdgeKey(
                            rs.getObject("source_symbol_id", UUID.class),
                            rs.getObject("target_symbol_id", UUID.class),
                            DependencyEdgeType.valueOf(rs.getString("edge_type")));
                    if (!activeEdges.containsKey(key)) {
                        staleIds.add(id);
                    }
                },
                repositoryVersionId, provenance);

        if (staleIds.isEmpty()) {
            return 0;
        }
        UUID[] idArray = staleIds.toArray(UUID[]::new);
        return jdbcTemplate.update(con -> {
            var ps = con.prepareStatement("DELETE FROM dependency_edges WHERE id = ANY(?)");
            ps.setArray(1, con.createArrayOf("uuid", idArray));
            return ps;
        });
    }

    private Map<String, UUID> loadFileIds(UUID repositoryVersionId) {
        Map<String, UUID> map = new HashMap<>();
        jdbcTemplate.query(
                "SELECT id, file_path FROM files WHERE repository_version_id = ?",
                rs -> {
                    map.put(rs.getString("file_path"), rs.getObject("id", UUID.class));
                },
                repositoryVersionId);
        return map;
    }

    private Map<String, UUID> loadSymbolIds(UUID repositoryVersionId) {
        Map<String, UUID> map = new HashMap<>();
        jdbcTemplate.query(
                "SELECT id, symbol_key FROM symbols WHERE repository_version_id = ?",
                rs -> {
                    map.put(rs.getString("symbol_key"), rs.getObject("id", UUID.class));
                },
                repositoryVersionId);
        return map;
    }

    private static Array toSqlTextArray(Connection con, List<String> values) throws SQLException {
        return con.createArrayOf("text", values.toArray(String[]::new));
    }
}
