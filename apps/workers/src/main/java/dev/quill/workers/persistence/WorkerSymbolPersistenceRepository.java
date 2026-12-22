package dev.quill.workers.persistence;

import dev.quill.engine.graph.resolution.VersionedSymbol;
import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.ParseProvenance;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import java.sql.Array;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional batch JDBC persistence for version-scoped {@link SemanticSymbol} records.
 * Preserves existing {@code symbols.id} values on re-indexing and removes stale symbols per file.
 */
@Repository
public class WorkerSymbolPersistenceRepository {

    public record PersistenceStats(int symbolsPersisted, int staleSymbolsDeleted) {
    }

    private record FileRef(UUID id, boolean isTest) {
    }

    private record PendingSymbol(UUID id, UUID fileId, boolean isTest, UUID parentId, SemanticSymbol symbol) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final WorkerFileInventoryRepository inventoryRepository;

    public WorkerSymbolPersistenceRepository(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new WorkerFileInventoryRepository(jdbcTemplate));
    }

    @Autowired
    public WorkerSymbolPersistenceRepository(
            JdbcTemplate jdbcTemplate,
            WorkerFileInventoryRepository inventoryRepository) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.inventoryRepository = Objects.requireNonNull(
                inventoryRepository, "inventoryRepository must not be null");
    }

    /**
     * Test-only unfenced symbol persistence helper.
     * Production worker paths must invoke {@link #persistChunkSymbols(UUID, Map, Set, VersionFencingContext)}.
     */
    @Transactional
    public PersistenceStats persistChunkSymbols(
            UUID repositoryVersionId,
            Map<String, List<SemanticSymbol>> symbolsByFilePath,
            Set<String> clearedFilePaths) {
        return persistChunkSymbolsInternal(repositoryVersionId, symbolsByFilePath, clearedFilePaths);
    }

    @Transactional
    public PersistenceStats persistChunkSymbols(
            UUID repositoryVersionId,
            Map<String, List<SemanticSymbol>> symbolsByFilePath,
            Set<String> clearedFilePaths,
            VersionFencingContext fencing) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        inventoryRepository.assertFencedOwnership(repositoryVersionId, fencing);
        return persistChunkSymbolsInternal(repositoryVersionId, symbolsByFilePath, clearedFilePaths);
    }

    private PersistenceStats persistChunkSymbolsInternal(
            UUID repositoryVersionId,
            Map<String, List<SemanticSymbol>> symbolsByFilePath,
            Set<String> clearedFilePaths) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(symbolsByFilePath, "symbolsByFilePath must not be null");
        Objects.requireNonNull(clearedFilePaths, "clearedFilePaths must not be null");

        if (symbolsByFilePath.isEmpty() && clearedFilePaths.isEmpty()) {
            return new PersistenceStats(0, 0);
        }

        Map<String, FileRef> fileMap = loadFileMap(repositoryVersionId);
        Map<String, UUID> existingKeys = loadExistingSymbolKeys(repositoryVersionId);

        List<PendingSymbol> allPending = new ArrayList<>();
        Map<UUID, List<String>> retainedKeysByFile = new HashMap<>();

        for (var entry : symbolsByFilePath.entrySet()) {
            FileRef fileRef = fileMap.get(entry.getKey());
            if (fileRef == null) {
                throw new IllegalStateException(
                        "File not registered in repositoryVersionId=" + repositoryVersionId
                                + " path=" + entry.getKey());
            }
            List<String> keysForFile = new ArrayList<>(entry.getValue().size());
            for (SemanticSymbol sym : entry.getValue()) {
                UUID symId = existingKeys.computeIfAbsent(sym.symbolKey(), k -> UUID.randomUUID());
                UUID parentId = sym.parentSymbolKey() == null ? null : existingKeys.get(sym.parentSymbolKey());
                allPending.add(new PendingSymbol(symId, fileRef.id(), fileRef.isTest(), parentId, sym));
                keysForFile.add(sym.symbolKey());
            }
            retainedKeysByFile.put(fileRef.id(), keysForFile);
        }

        // Upsert in topological waves (roots, then children whose parents are already persisted)
        Set<UUID> persistedIds = new java.util.HashSet<>();
        List<PendingSymbol> remaining = new ArrayList<>(allPending);
        while (!remaining.isEmpty()) {
            List<PendingSymbol> wave = new ArrayList<>();
            List<PendingSymbol> next = new ArrayList<>();
            for (PendingSymbol p : remaining) {
                if (p.parentId() == null || persistedIds.contains(p.parentId())) {
                    wave.add(p);
                } else {
                    next.add(p);
                }
            }
            if (wave.isEmpty()) {
                // Fallback for pre-existing parents already in DB from an earlier chunk
                batchUpsert(repositoryVersionId, remaining);
                break;
            }
            batchUpsert(repositoryVersionId, wave);
            wave.forEach(p -> persistedIds.add(p.id()));
            remaining = next;
        }

        int deleted = 0;
        for (var entry : retainedKeysByFile.entrySet()) {
            UUID fileId = entry.getKey();
            String[] keys = entry.getValue().toArray(String[]::new);
            if (keys.length == 0) {
                deleted += jdbcTemplate.update(
                        "DELETE FROM symbols WHERE repository_version_id = ? AND file_id = ?",
                        repositoryVersionId, fileId);
            } else {
                deleted += jdbcTemplate.update(con -> {
                    var ps = con.prepareStatement(
                            "DELETE FROM symbols WHERE repository_version_id = ? "
                                    + "AND file_id = ? AND NOT (symbol_key = ANY(?))");
                    ps.setObject(1, repositoryVersionId);
                    ps.setObject(2, fileId);
                    ps.setArray(3, con.createArrayOf("text", keys));
                    return ps;
                });
            }
        }

        for (String path : clearedFilePaths) {
            FileRef fileRef = fileMap.get(path);
            if (fileRef != null && !retainedKeysByFile.containsKey(fileRef.id())) {
                deleted += jdbcTemplate.update(
                        "DELETE FROM symbols WHERE repository_version_id = ? AND file_id = ?",
                        repositoryVersionId, fileRef.id());
            }
        }

        return new PersistenceStats(allPending.size(), deleted);
    }

    /**
     * Loads all persisted {@link SemanticSymbol} records for a repository version in a single
     * batched query, paired with their owning {@code repositoryId} and {@code repositoryVersionId}.
     */
    @Transactional(readOnly = true)
    public List<VersionedSymbol> loadVersionSymbols(UUID repositoryVersionId, UUID repositoryId) {
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");

        String sql = """
                SELECT s.id, s.symbol_key, s.identity_version, p.symbol_key AS parent_symbol_key,
                       f.file_path, s.qualified_name, s.simple_name, s.kind, s.canonical_signature,
                       s.visibility, s.modifiers, s.annotations, s.type_parameters, s.return_type,
                       s.extends_types, s.implements_types, s.throws_types, s.start_line, s.end_line,
                       s.start_byte, s.end_byte, s.extraction_status
                FROM symbols s
                JOIN files f ON f.id = s.file_id AND f.repository_version_id = s.repository_version_id
                LEFT JOIN symbols p ON p.id = s.parent_symbol_id
                    AND p.repository_version_id = s.repository_version_id
                WHERE s.repository_version_id = ?
                ORDER BY s.symbol_key
                """;
        var provenance = new ParseProvenance("tree-sitter-ng", "0.26.3", "tree-sitter-java", "0.23.5");
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            String kindStr = rs.getString("kind");
            JavaDeclarationKind kind = "MODULE".equals(kindStr)
                    ? JavaDeclarationKind.CLASS
                    : JavaDeclarationKind.valueOf(kindStr);
            int startByte = rs.getObject("start_byte") != null ? rs.getInt("start_byte") : 0;
            int endByte = rs.getObject("end_byte") != null ? rs.getInt("end_byte") : startByte;
            var sym = new SemanticSymbol(
                    rs.getString("symbol_key"),
                    rs.getString("identity_version"),
                    rs.getString("parent_symbol_key"),
                    rs.getString("file_path"),
                    rs.getString("qualified_name"),
                    rs.getString("simple_name"),
                    kind,
                    rs.getString("canonical_signature"),
                    rs.getString("visibility"),
                    readTextArray(rs, "modifiers"),
                    readTextArray(rs, "annotations"),
                    readTextArray(rs, "type_parameters"),
                    rs.getString("return_type"),
                    readTextArray(rs, "extends_types"),
                    readTextArray(rs, "implements_types"),
                    readTextArray(rs, "throws_types"),
                    rs.getInt("start_line"),
                    rs.getInt("end_line"),
                    startByte,
                    endByte,
                    ParseStatus.valueOf(rs.getString("extraction_status")),
                    provenance);
            return new VersionedSymbol(repositoryId.toString(), repositoryVersionId.toString(), sym);
        }, repositoryVersionId);
    }

    private static List<String> readTextArray(ResultSet rs, String column) throws SQLException {
        Array arr = rs.getArray(column);
        if (arr == null) {
            return List.of();
        }
        String[] values = (String[]) arr.getArray();
        return values == null ? List.of() : Arrays.asList(values);
    }

    private Map<String, FileRef> loadFileMap(UUID repositoryVersionId) {
        Map<String, FileRef> map = new HashMap<>();
        jdbcTemplate.query(
                "SELECT id, file_path, is_test FROM files WHERE repository_version_id = ?",
                rs -> {
                    map.put(rs.getString("file_path"),
                            new FileRef(rs.getObject("id", UUID.class), rs.getBoolean("is_test")));
                },
                repositoryVersionId);
        return map;
    }

    private Map<String, UUID> loadExistingSymbolKeys(UUID repositoryVersionId) {
        Map<String, UUID> map = new HashMap<>();
        jdbcTemplate.query(
                "SELECT symbol_key, id FROM symbols WHERE repository_version_id = ?",
                rs -> {
                    map.put(rs.getString("symbol_key"), rs.getObject("id", UUID.class));
                },
                repositoryVersionId);
        return map;
    }

    private void batchUpsert(UUID repositoryVersionId, List<PendingSymbol> items) {
        if (items.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO symbols (
                    id, repository_version_id, file_id, parent_symbol_id, symbol_key, identity_version,
                    qualified_name, simple_name, kind, visibility, canonical_signature, signature,
                    modifiers, annotations, type_parameters, return_type, extends_types, implements_types,
                    throws_types, resolution_source, start_line, end_line, start_byte, end_byte,
                    is_test, extraction_status
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'TREE_SITTER', ?, ?, ?, ?, ?, ?)
                ON CONFLICT (repository_version_id, symbol_key) DO UPDATE
                SET file_id = EXCLUDED.file_id,
                    parent_symbol_id = EXCLUDED.parent_symbol_id,
                    identity_version = EXCLUDED.identity_version,
                    qualified_name = EXCLUDED.qualified_name,
                    simple_name = EXCLUDED.simple_name,
                    kind = EXCLUDED.kind,
                    visibility = EXCLUDED.visibility,
                    canonical_signature = EXCLUDED.canonical_signature,
                    signature = EXCLUDED.signature,
                    modifiers = EXCLUDED.modifiers,
                    annotations = EXCLUDED.annotations,
                    type_parameters = EXCLUDED.type_parameters,
                    return_type = EXCLUDED.return_type,
                    extends_types = EXCLUDED.extends_types,
                    implements_types = EXCLUDED.implements_types,
                    throws_types = EXCLUDED.throws_types,
                    start_line = EXCLUDED.start_line,
                    end_line = EXCLUDED.end_line,
                    start_byte = EXCLUDED.start_byte,
                    end_byte = EXCLUDED.end_byte,
                    is_test = EXCLUDED.is_test,
                    extraction_status = EXCLUDED.extraction_status
                """;
        jdbcTemplate.batchUpdate(sql, items, 500, (ps, item) -> {
            SemanticSymbol s = item.symbol();
            Connection con = ps.getConnection();
            ps.setObject(1, item.id());
            ps.setObject(2, repositoryVersionId);
            ps.setObject(3, item.fileId());
            ps.setObject(4, item.parentId());
            ps.setString(5, s.symbolKey());
            ps.setString(6, s.identityVersion());
            ps.setString(7, s.qualifiedName());
            ps.setString(8, truncateSimpleName(s.simpleName()));
            ps.setString(9, s.kind().name());
            ps.setString(10, s.visibility());
            ps.setString(11, s.canonicalSignature());
            ps.setString(12, s.canonicalSignature());
            ps.setArray(13, toSqlTextArray(con, s.modifiers()));
            ps.setArray(14, toSqlTextArray(con, s.annotations()));
            ps.setArray(15, toSqlTextArray(con, s.typeParameters()));
            ps.setString(16, s.returnType());
            ps.setArray(17, toSqlTextArray(con, s.extendsTypes()));
            ps.setArray(18, toSqlTextArray(con, s.implementsTypes()));
            ps.setArray(19, toSqlTextArray(con, s.throwsTypes()));
            ps.setInt(20, s.startLine());
            ps.setInt(21, s.endLine());
            ps.setInt(22, s.startByte());
            ps.setInt(23, s.endByte());
            ps.setBoolean(24, item.isTest());
            ps.setString(25, s.extractionStatus().name());
        });
    }

    private static Array toSqlTextArray(Connection con, List<String> values) throws SQLException {
        return con.createArrayOf("text", values.toArray(String[]::new));
    }

    private static String truncateSimpleName(String name) {
        return name.length() <= 255 ? name : name.substring(0, 255);
    }
}
