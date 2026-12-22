package dev.quill.backend.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.quill.backend.AbstractPostgresIntegrationTest;
import dev.quill.backend.api.RepositoryExplorerController;
import dev.quill.backend.api.RepositoryExplorerService;
import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.RepositoryDetailDto;
import dev.quill.backend.api.dto.RepositoryFileDetailDto;
import dev.quill.backend.api.dto.RepositoryFileDto;
import dev.quill.backend.api.dto.RepositoryVersionDto;
import dev.quill.backend.api.dto.SymbolDependenciesDto;
import dev.quill.backend.api.dto.SymbolDetailDto;
import dev.quill.backend.api.dto.SymbolReferenceDto;
import dev.quill.backend.api.dto.SymbolReferenceSummaryDto;
import dev.quill.backend.api.dto.SymbolSummaryDto;
import dev.quill.backend.common.GlobalExceptionHandler;
import dev.quill.backend.common.ResourceNotFoundException;
import dev.quill.backend.persistence.jdbc.RepositoryExplorerJdbcRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@SpringBootTest
@ActiveProfiles("test")
class RepositoryExplorerJdbcRepositoryIT extends AbstractPostgresIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RepositoryExplorerJdbcRepository repository;

    @Autowired
    private RepositoryExplorerService service;

    private MockMvc mockMvc;

    private UUID repoA;
    private UUID repoDeleted;
    private UUID repoB;
    private UUID verOld;
    private UUID verNew;
    private UUID verB;
    private UUID fileMain;
    private UUID fileMainTest;
    private UUID fileUnderscore;
    private UUID fileOld;
    private UUID symMainClass;
    private UUID symSolveStr;
    private UUID symSolveArr;
    private UUID symHelperRun;
    private UUID symTestMethod;
    private UUID symOld;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new RepositoryExplorerController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        jdbcTemplate.execute(
                "TRUNCATE TABLE analysis_jobs, symbol_references, dependency_edges, symbols, files, "
                        + "repository_versions, repositories, github_installations CASCADE");

        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (777, 'acme', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class);

        repoA = insertRepo(instId, 1001L, "acme", "algo", true, "ACTIVE");
        repoDeleted = insertRepo(instId, 1002L, "acme", "deleted-repo", false, "PENDING_DELETE");
        repoB = insertRepo(instId, 1003L, "acme", "other", false, "ACTIVE");

        verOld = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status, created_at, indexed_at) "
                        + "VALUES (?, '1111111111111111111111111111111111111111', 'READY', "
                        + "now() - interval '2 hours', now() - interval '2 hours') RETURNING id",
                UUID.class, repoA);

        verNew = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status, created_at, indexed_at) "
                        + "VALUES (?, '2222222222222222222222222222222222222222', 'READY', "
                        + "now() - interval '10 minutes', now()) RETURNING id",
                UUID.class, repoA);

        verB = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status, created_at, indexed_at) "
                        + "VALUES (?, '3333333333333333333333333333333333333333', 'PENDING', now(), NULL) RETURNING id",
                UUID.class, repoB);

        jdbcTemplate.update(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status, attempt_count, max_attempts, started_at, completed_at) "
                        + "VALUES (?, ?, 'INDEX_REPOSITORY', '2222222222222222222222222222222222222222', "
                        + "'index-repo-new', 'COMPLETED', 1, 3, now() - interval '1 minute', now())",
                repoA, verNew);

        fileOld = insertFile(verOld, "src/Old.java", "JAVA", "h-old", 12, false);
        symOld = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, qualified_name, simple_name, "
                        + "kind, resolution_source, start_line, end_line) "
                        + "VALUES (?, ?, 'quill-java-sym-v1:CLASS:Old', 'Old', 'Old', 'CLASS', 'TREE_SITTER', 1, 12) "
                        + "RETURNING id",
                UUID.class, verOld, fileOld);

        fileMain = insertFile(verNew, "src/main/java/com/example/Main.java", "JAVA", "h-main", 45, false);
        fileMainTest = insertFile(verNew, "src/test/java/com/example/MainTest.java", "JAVA", "h-test", 20, true);
        fileUnderscore = insertFile(
                verNew, "src/main/java/com/example/SST_2D_Arrays.java", "JAVA", "h-sst", 80, false);
        insertFile(verNew, "README.md", "MARKDOWN", "h-md", 10, false);

        symMainClass = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, identity_version, "
                        + "qualified_name, simple_name, canonical_signature, signature, kind, visibility, "
                        + "resolution_source, return_type, modifiers, annotations, type_parameters, "
                        + "extends_types, implements_types, throws_types, start_line, end_line, "
                        + "start_byte, end_byte, is_test, extraction_status) "
                        + "VALUES (?, ?, 'quill-java-sym-v1:CLASS:com.example.Main', 'quill-java-sym-v1', "
                        + "'com.example.Main', 'Main', 'com.example.Main', 'public class Main<T>', "
                        + "'CLASS', 'PUBLIC', 'TREE_SITTER', NULL, ARRAY['public'], ARRAY['@Service'], "
                        + "ARRAY['T'], ARRAY['BaseService'], ARRAY['Runnable'], ARRAY[]::TEXT[], "
                        + "3, 45, 20, 900, false, 'PARSED') RETURNING id",
                UUID.class, verNew, fileMain);

        symSolveStr = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, parent_symbol_id, symbol_key, identity_version, "
                        + "qualified_name, simple_name, canonical_signature, signature, kind, visibility, "
                        + "resolution_source, return_type, modifiers, annotations, type_parameters, "
                        + "extends_types, implements_types, throws_types, start_line, end_line, "
                        + "start_byte, end_byte, is_test, extraction_status) "
                        + "VALUES (?, ?, ?, 'quill-java-sym-v1:METHOD:com.example.Main#solve(String)', "
                        + "'quill-java-sym-v1', 'com.example.Main.solve', 'solve', "
                        + "'solve(java.lang.String)', 'public void solve(String s)', "
                        + "'METHOD', 'PUBLIC', 'TREE_SITTER', 'void', ARRAY['public'], ARRAY['@Override'], "
                        + "ARRAY[]::TEXT[], ARRAY[]::TEXT[], ARRAY[]::TEXT[], ARRAY['IllegalArgumentException'], "
                        + "10, 20, 120, 320, false, 'PARSED') RETURNING id",
                UUID.class, verNew, fileMain, symMainClass);

        symSolveArr = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, parent_symbol_id, symbol_key, identity_version, "
                        + "qualified_name, simple_name, canonical_signature, signature, kind, visibility, "
                        + "resolution_source, return_type, modifiers, start_line, end_line, "
                        + "start_byte, end_byte, is_test, extraction_status) "
                        + "VALUES (?, ?, ?, 'quill-java-sym-v1:METHOD:com.example.Main#solve(int[],int,int)', "
                        + "'quill-java-sym-v1', 'com.example.Main.solve', 'solve', "
                        + "'solve(int[],int,int)', 'public int solve(int[] grid, int r, int c)', "
                        + "'METHOD', 'PUBLIC', 'TREE_SITTER', 'int', ARRAY['public'], "
                        + "22, 35, 340, 620, false, 'PARSED') RETURNING id",
                UUID.class, verNew, fileMain, symMainClass);

        symHelperRun = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, identity_version, "
                        + "qualified_name, simple_name, canonical_signature, kind, visibility, "
                        + "resolution_source, start_line, end_line, is_test, extraction_status) "
                        + "VALUES (?, ?, 'quill-java-sym-v1:METHOD:com.example.SST_2D_Arrays#run()', "
                        + "'quill-java-sym-v1', 'com.example.SST_2D_Arrays.run', 'run', 'run()', "
                        + "'METHOD', 'PUBLIC', 'TREE_SITTER', 5, 25, false, 'PARSED') RETURNING id",
                UUID.class, verNew, fileUnderscore);

        symTestMethod = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, identity_version, "
                        + "qualified_name, simple_name, canonical_signature, kind, visibility, "
                        + "resolution_source, start_line, end_line, is_test, extraction_status) "
                        + "VALUES (?, ?, 'quill-java-sym-v1:METHOD:com.example.MainTest#testSolve()', "
                        + "'quill-java-sym-v1', 'com.example.MainTest.testSolve', 'testSolve', 'testSolve()', "
                        + "'METHOD', 'PACKAGE', 'TREE_SITTER', 8, 18, true, 'PARSED') RETURNING id",
                UUID.class, verNew, fileMainTest);

        // References covering all 5 statuses plus incoming reference
        insertRef(verNew, fileMain, symSolveStr, symHelperRun, "rk-res-1", "CALL",
                "RESOLVED", "MEMBER_LOOKUP", "run", null, null, null, 14, 4);
        insertRef(verNew, fileMain, symSolveStr, symHelperRun, "rk-res-2", "CALL",
                "RESOLVED", "MEMBER_LOOKUP", "run", null, null, null, 18, 4);
        insertRef(verNew, fileMain, symSolveStr, null, "rk-ext", "TYPE_REF",
                "EXTERNAL", "JAVA_LANG", "String", null, "java.lang.String", null, 10, 18);
        insertRef(verNew, fileMain, symSolveStr, null, "rk-amb", "CALL",
                "AMBIGUOUS", "MEMBER_LOOKUP", "helper",
                new String[]{"k-cand-1", "k-cand-2"}, null, "MULTIPLE_OVERLOADS", 15, 8);
        insertRef(verNew, fileMain, symSolveStr, null, "rk-unres", "FIELD_ACCESS",
                "UNRESOLVED", "NONE", "unknownField", null, null, "SYMBOL_NOT_FOUND", 16, 12);
        insertRef(verNew, fileMain, symSolveStr, null, "rk-unsup", "METHOD_REF",
                "UNSUPPORTED", "NONE", "accept", null, null, "METHOD_REF_UNSUPPORTED", 17, 10);
        insertRef(verNew, fileMainTest, symTestMethod, symSolveStr, "rk-in-1", "CALL",
                "RESOLVED", "MEMBER_LOOKUP", "solve", null, null, null, 12, 8);

        // Real persisted dependency edges
        jdbcTemplate.update(
                "INSERT INTO dependency_edges (repository_version_id, source_symbol_id, target_symbol_id, "
                        + "edge_type, provenance, confidence, weight) "
                        + "VALUES (?, ?, ?, 'CALLS', 'TREE_SITTER', 0.95, 1.0)",
                verNew, symSolveStr, symHelperRun);
        jdbcTemplate.update(
                "INSERT INTO dependency_edges (repository_version_id, source_symbol_id, target_symbol_id, "
                        + "edge_type, provenance, confidence, weight) "
                        + "VALUES (?, ?, ?, 'TESTS', 'DERIVED_CALL_GRAPH', 0.90, 1.0)",
                verNew, symTestMethod, symSolveStr);
    }

    @Test
    void enforcesRepositoryDetailVersionsAndIsolation() throws Exception {
        RepositoryDetailDto detail = service.getRepositoryDetail(repoA.toString());
        assertEquals("acme/algo", detail.fullName());
        assertTrue(detail.isPrivate());
        assertEquals("READY", detail.latestIndexStatus());
        assertEquals(verNew, detail.latestVersionId());
        assertEquals(4L, detail.fileCount());
        assertEquals(3L, detail.javaFileCount());
        assertEquals(5L, detail.symbolCount());
        assertEquals(7L, detail.referenceCount());
        assertEquals(3L, detail.resolvedReferenceCount());
        assertEquals(1L, detail.unresolvedReferenceCount());
        assertEquals(1L, detail.ambiguousReferenceCount());
        assertEquals(1L, detail.externalReferenceCount());
        assertEquals(1L, detail.unsupportedReferenceCount());
        assertEquals(2L, detail.edgeCount());

        // Deleted or non-existent repo returns 404
        assertThrows(ResourceNotFoundException.class, () -> service.getRepositoryDetail(repoDeleted.toString()));
        mockMvc.perform(get("/api/v1/repositories/{repoId}", repoDeleted))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/repositories/{repoId}", UUID.randomUUID()))
                .andExpect(status().isNotFound());

        // Versions are deterministically ordered newest first and isolated per repo
        PagedResponse<RepositoryVersionDto> versions = service.listVersions(repoA.toString(), 0, 10);
        assertEquals(2L, versions.totalItems());
        assertEquals(verNew, versions.items().get(0).id());
        assertNotNull(versions.items().get(0).latestJob());
        assertEquals("INDEX_REPOSITORY", versions.items().get(0).latestJob().jobType());
        assertEquals(verOld, versions.items().get(1).id());
        assertNull(versions.items().get(1).latestJob());

        // Cross-repo version access must fail closed with 404
        assertThrows(ResourceNotFoundException.class,
                () -> service.listFiles(repoA.toString(), verB.toString(), 0, 20, null, null, null, null));
        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/files", repoA, verB))
                .andExpect(status().isNotFound());
    }

    @Test
    void filtersFilesSafelyIncludingEscapedUnderscoresAndIsolatesVersions() throws Exception {
        PagedResponse<RepositoryFileDto> allFiles = service.listFiles(
                repoA.toString(), verNew.toString(), 0, 10, null, null, null, null);
        assertEquals(4L, allFiles.totalItems());

        PagedResponse<RepositoryFileDto> testOnly = service.listFiles(
                repoA.toString(), verNew.toString(), 0, 10, "JAVA", "TEST", null, null);
        assertEquals(1L, testOnly.totalItems());
        assertEquals(fileMainTest, testOnly.items().get(0).id());

        PagedResponse<RepositoryFileDto> sstPrefix = service.listFiles(
                repoA.toString(), verNew.toString(), 0, 10, null, null, Boolean.FALSE,
                "src/main/java/com/example/SST_");
        assertEquals(1L, sstPrefix.totalItems());
        assertEquals(fileUnderscore, sstPrefix.items().get(0).id());

        // Empty version yields clean empty page
        PagedResponse<RepositoryFileDto> emptyVer = service.listFiles(
                repoB.toString(), verB.toString(), 0, 10, null, null, null, null);
        assertEquals(0L, emptyVer.totalItems());
        assertTrue(emptyVer.items().isEmpty());

        RepositoryFileDetailDto fileDetail = service.getFileDetail(
                repoA.toString(), verNew.toString(), fileMain.toString());
        assertEquals(3, fileDetail.symbols().size());
        assertEquals(2L, fileDetail.referenceStatusCounts().get("RESOLVED"));
        assertEquals(1L, fileDetail.referenceStatusCounts().get("UNRESOLVED"));

        // Cross-version file isolation
        assertThrows(ResourceNotFoundException.class,
                () -> service.getFileDetail(repoA.toString(), verNew.toString(), fileOld.toString()));
        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/files/{fileId}",
                        repoA, verNew, fileOld))
                .andExpect(status().isNotFound());
    }

    @Test
    void listsOverloadedSymbolsWithCompleteMetadataAndVersionIsolation() throws Exception {
        PagedResponse<SymbolSummaryDto> methods = service.listSymbols(
                repoA.toString(), verNew.toString(), 0, 20, fileMain.toString(), "METHOD", "solve");
        assertEquals(2L, methods.totalItems());
        assertEquals("solve(java.lang.String)", methods.items().get(0).canonicalSignature());
        assertEquals("solve(int[],int,int)", methods.items().get(1).canonicalSignature());
        assertFalse(methods.items().get(0).id().equals(methods.items().get(1).id()));
        assertFalse(methods.items().get(0).symbolKey().equals(methods.items().get(1).symbolKey()));

        SymbolDetailDto classDetail = service.getSymbolDetail(
                repoA.toString(), verNew.toString(), symMainClass.toString());
        assertEquals(List.of("public"), classDetail.modifiers());
        assertEquals(List.of("@Service"), classDetail.annotations());
        assertEquals(List.of("T"), classDetail.typeParameters());
        assertEquals(List.of("BaseService"), classDetail.extendsTypes());
        assertEquals(List.of("Runnable"), classDetail.implementsTypes());

        SymbolDetailDto methodDetail = service.getSymbolDetail(
                repoA.toString(), verNew.toString(), symSolveStr.toString());
        assertEquals(symMainClass, methodDetail.parentSymbolId());
        assertEquals("void", methodDetail.returnType());
        assertEquals(List.of("IllegalArgumentException"), methodDetail.throwsTypes());
        assertEquals(10, methodDetail.span().startLine());

        // Cross-version symbol access fails closed
        assertThrows(ResourceNotFoundException.class,
                () -> service.getSymbolDetail(repoA.toString(), verNew.toString(), symOld.toString()));
        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}",
                        repoA, verNew, symOld))
                .andExpect(status().isNotFound());
    }

    @Test
    void summarizesReferencesPreservesAllStatusesAndBuildsDirectDependencyNeighborhood() throws Exception {
        SymbolReferenceSummaryDto summary = service.getSymbolReferenceSummary(
                repoA.toString(), verNew.toString(), symSolveStr.toString());
        assertEquals(6L, summary.outgoing().total());
        assertEquals(2L, summary.outgoing().byResolutionStatus().get("RESOLVED"));
        assertEquals(1L, summary.outgoing().byResolutionStatus().get("EXTERNAL"));
        assertEquals(1L, summary.outgoing().byResolutionStatus().get("AMBIGUOUS"));
        assertEquals(1L, summary.outgoing().byResolutionStatus().get("UNRESOLVED"));
        assertEquals(1L, summary.outgoing().byResolutionStatus().get("UNSUPPORTED"));
        assertEquals(1L, summary.incoming().total());
        assertEquals(1L, summary.incoming().byResolutionStatus().get("RESOLVED"));

        PagedResponse<SymbolReferenceDto> ambRefs = service.listSymbolReferences(
                repoA.toString(), verNew.toString(), symSolveStr.toString(),
                0, 20, "OUTGOING", "AMBIGUOUS", null);
        assertEquals(1L, ambRefs.totalItems());
        assertEquals(List.of("k-cand-1", "k-cand-2"), ambRefs.items().get(0).candidateTargetSymbolKeys());
        assertEquals("MULTIPLE_OVERLOADS", ambRefs.items().get(0).diagnosticCode());

        SymbolDependenciesDto deps = service.getSymbolDependencies(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), "ALL", null, 100);
        assertEquals(1, deps.outgoing().size());
        assertEquals("CALLS", deps.outgoing().get(0).edgeType());
        assertEquals(2, deps.outgoing().get(0).evidenceSpans().size());
        assertEquals(14, deps.outgoing().get(0).evidenceSpans().get(0).startLine());
        assertEquals(18, deps.outgoing().get(0).evidenceSpans().get(1).startLine());

        assertEquals(1, deps.incoming().size());
        assertEquals("TESTS", deps.incoming().get(0).edgeType());
        assertEquals(1, deps.incoming().get(0).evidenceSpans().size());
        assertFalse(deps.outgoingTruncated());
        assertFalse(deps.incomingTruncated());

        // Endpoint HTTP check end-to-end
        mockMvc.perform(get(
                "/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}/dependencies",
                repoA, verNew, symSolveStr))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outgoing[0].targetSymbol.symbolKey")
                        .value("quill-java-sym-v1:METHOD:com.example.SST_2D_Arrays#run()"))
                .andExpect(jsonPath("$.incoming[0].sourceSymbol.simpleName").value("testSolve"));
    }

    @Test
    void verifiesPaginationBoundariesNullEndpointsUnresolvedRetrievalEdgeTruncationAndEmptyRepo() throws Exception {
        // PENDING_DELETE excluded on listVersions as well
        assertThrows(ResourceNotFoundException.class, () -> service.listVersions(repoDeleted.toString(), 0, 10));

        // Cross-version & cross-repo isolation on reference summary, reference list, and dependencies
        assertThrows(ResourceNotFoundException.class,
                () -> service.getSymbolReferenceSummary(repoA.toString(), verNew.toString(), symOld.toString()));
        assertThrows(ResourceNotFoundException.class,
                () -> service.listSymbolReferences(
                        repoA.toString(), verNew.toString(), symOld.toString(), 0, 10, "ALL", null, null));
        assertThrows(ResourceNotFoundException.class,
                () -> service.getSymbolDependencies(
                        repoA.toString(), verNew.toString(), symOld.toString(), "ALL", null, 10));
        assertThrows(ResourceNotFoundException.class,
                () -> service.getSymbolDependencies(
                        repoB.toString(), verNew.toString(), symSolveStr.toString(), "ALL", null, 10));
        assertThrows(ResourceNotFoundException.class,
                () -> service.getSymbolDependencies(
                        repoB.toString(), verB.toString(), symSolveStr.toString(), "ALL", null, 10));

        // Unresolved, External, Unsupported, Incoming, and ALL direction reference retrieval
        PagedResponse<SymbolReferenceDto> unresolved = service.listSymbolReferences(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), 0, 20, "OUTGOING", "UNRESOLVED", null);
        assertEquals(1L, unresolved.totalItems());
        assertNull(unresolved.items().get(0).targetSymbol());
        assertEquals("SYMBOL_NOT_FOUND", unresolved.items().get(0).diagnosticCode());
        assertEquals("NONE", unresolved.items().get(0).resolutionMethod());

        PagedResponse<SymbolReferenceDto> external = service.listSymbolReferences(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), 0, 20, "OUTGOING", "EXTERNAL", null);
        assertEquals(1L, external.totalItems());
        assertNull(external.items().get(0).targetSymbol());
        assertEquals("java.lang.String", external.items().get(0).externalFqn());

        PagedResponse<SymbolReferenceDto> incoming = service.listSymbolReferences(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), 0, 20, "INCOMING", null, null);
        assertEquals(1L, incoming.totalItems());
        assertEquals("INCOMING", incoming.items().get(0).direction());

        PagedResponse<SymbolReferenceDto> allRefs = service.listSymbolReferences(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), 0, 20, "ALL", null, null);
        assertEquals(7L, allRefs.totalItems());

        // Symbol with zero references and zero dependency edges returns empty cleanly
        SymbolReferenceSummaryDto emptySummary = service.getSymbolReferenceSummary(
                repoA.toString(), verNew.toString(), symMainClass.toString());
        assertEquals(0L, emptySummary.outgoing().total());
        assertEquals(0L, emptySummary.incoming().total());
        SymbolDependenciesDto emptyDeps = service.getSymbolDependencies(
                repoA.toString(), verNew.toString(), symMainClass.toString(), "ALL", null, 50);
        assertTrue(emptyDeps.outgoing().isEmpty());
        assertTrue(emptyDeps.incoming().isEmpty());

        // Out-of-range pagination hits fallback exact count queries cleanly
        PagedResponse<RepositoryVersionDto> outOfRangeVers = service.listVersions(repoA.toString(), 5, 10);
        assertTrue(outOfRangeVers.items().isEmpty());
        assertEquals(2L, outOfRangeVers.totalItems());
        assertEquals(1, outOfRangeVers.totalPages());

        PagedResponse<RepositoryFileDto> outOfRangeFiles = service.listFiles(
                repoA.toString(), verNew.toString(), 5, 10, null, null, null, null);
        assertTrue(outOfRangeFiles.items().isEmpty());
        assertEquals(4L, outOfRangeFiles.totalItems());

        PagedResponse<SymbolSummaryDto> outOfRangeSymbols = service.listSymbols(
                repoA.toString(), verNew.toString(), 5, 10, null, null, null);
        assertTrue(outOfRangeSymbols.items().isEmpty());
        assertEquals(5L, outOfRangeSymbols.totalItems());

        PagedResponse<SymbolReferenceDto> outOfRangeRefs = service.listSymbolReferences(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), 5, 10, "ALL", null, null);
        assertTrue(outOfRangeRefs.items().isEmpty());
        assertEquals(7L, outOfRangeRefs.totalItems());

        // Nullable source_symbol_id on FILE_LEVEL incoming reference
        jdbcTemplate.update(
                "INSERT INTO symbol_references (repository_version_id, source_file_id, source_symbol_id, "
                        + "target_symbol_id, reference_key, reference_kind, candidate_target_name, "
                        + "resolution_status, resolution_method, candidate_target_symbol_keys, "
                        + "start_byte, end_byte, start_line, end_line, start_column, end_column, "
                        + "attribution_status, provenance) "
                        + "VALUES (?, ?, NULL, ?, 'rk-file-in', 'IMPORT', 'SST_2D_Arrays.run', "
                        + "'RESOLVED', 'STATIC_IMPORT', ARRAY[]::TEXT[], 0, 10, 2, 2, 0, 10, "
                        + "'FILE_LEVEL', 'TREE_SITTER')",
                verNew, fileMain, symHelperRun);
        PagedResponse<SymbolReferenceDto> fileLevelIn = service.listSymbolReferences(
                repoA.toString(), verNew.toString(), symHelperRun.toString(), 0, 10, "INCOMING", "RESOLVED", "IMPORT");
        assertEquals(1L, fileLevelIn.totalItems());
        assertNull(fileLevelIn.items().get(0).sourceSymbol());
        assertEquals("FILE_LEVEL", fileLevelIn.items().get(0).attributionStatus());

        // Second outgoing edge to verify edgeType filtering, provenance/confidence/weight, and limit truncation
        jdbcTemplate.update(
                "INSERT INTO dependency_edges (repository_version_id, source_symbol_id, target_symbol_id, "
                        + "edge_type, provenance, confidence, weight) "
                        + "VALUES (?, ?, ?, 'DEPENDS_ON', 'SCIP', 0.85, 0.5)",
                verNew, symSolveStr, symSolveArr);

        SymbolDependenciesDto truncatedOut = service.getSymbolDependencies(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), "OUTGOING", null, 1);
        assertEquals(1, truncatedOut.outgoing().size());
        assertTrue(truncatedOut.outgoingTruncated());
        assertTrue(truncatedOut.incoming().isEmpty());
        assertFalse(truncatedOut.incomingTruncated());

        SymbolDependenciesDto callsOnly = service.getSymbolDependencies(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), "OUTGOING", "CALLS", 10);
        assertEquals(1, callsOnly.outgoing().size());
        assertEquals("TREE_SITTER", callsOnly.outgoing().get(0).provenance());
        assertEquals(0.95d, callsOnly.outgoing().get(0).confidence(), 0.001d);
        assertEquals(1.0d, callsOnly.outgoing().get(0).weight(), 0.001d);
        assertEquals("MEMBER_LOOKUP", callsOnly.outgoing().get(0).evidenceSpans().get(0).resolutionMethod());

        SymbolDependenciesDto testsIn = service.getSymbolDependencies(
                repoA.toString(), verNew.toString(), symSolveStr.toString(), "INCOMING", "TESTS", 10);
        assertEquals(1, testsIn.incoming().size());
        assertEquals("DERIVED_CALL_GRAPH", testsIn.incoming().get(0).provenance());
        assertEquals(0.90d, testsIn.incoming().get(0).confidence(), 0.001d);

        // Repository with zero versions
        UUID instId = jdbcTemplate.queryForObject("SELECT id FROM github_installations LIMIT 1", UUID.class);
        UUID repoEmpty = insertRepo(instId, 1004L, "acme", "empty-repo", false, "ACTIVE");
        RepositoryDetailDto emptyRepoDetail = service.getRepositoryDetail(repoEmpty.toString());
        assertNull(emptyRepoDetail.latestVersionId());
        assertNull(emptyRepoDetail.latestCommitSha());
        assertNull(emptyRepoDetail.latestIndexStatus());
        assertEquals(0L, emptyRepoDetail.fileCount());
        assertEquals(0L, emptyRepoDetail.edgeCount());
        PagedResponse<RepositoryVersionDto> emptyVersions = service.listVersions(repoEmpty.toString(), 0, 10);
        assertTrue(emptyVersions.items().isEmpty());
        assertEquals(0L, emptyVersions.totalItems());
    }

    private UUID insertRepo(
            UUID instId, long githubRepoId, String owner, String name, boolean isPrivate, String status) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, "
                        + "default_branch, primary_language, is_private, status) "
                        + "VALUES (?, ?, ?, ?, ?, 'main', 'JAVA', ?, ?) RETURNING id",
                UUID.class, instId, githubRepoId, owner, name, owner + "/" + name, isPrivate, status);
    }

    private UUID insertFile(
            UUID versionId, String path, String language, String hash, int lineCount, boolean isTest) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO files (repository_version_id, file_path, language, content_hash, line_count, is_test) "
                        + "VALUES (?, ?, ?, ?, ?, ?) RETURNING id",
                UUID.class, versionId, path, language, hash, lineCount, isTest);
    }

    private void insertRef(
            UUID versionId,
            UUID sourceFileId,
            UUID sourceSymbolId,
            UUID targetSymbolId,
            String referenceKey,
            String kind,
            String status,
            String method,
            String candidateName,
            String[] candidateKeys,
            String externalFqn,
            String diagnosticCode,
            int line,
            int col) {
        String[] safeCandidateKeys = candidateKeys == null ? new String[0] : candidateKeys;
        jdbcTemplate.update(
                "INSERT INTO symbol_references (repository_version_id, source_file_id, source_symbol_id, "
                        + "target_symbol_id, reference_key, reference_kind, candidate_target_name, "
                        + "resolution_status, resolution_method, candidate_target_symbol_keys, "
                        + "external_fqn, diagnostic_code, start_byte, end_byte, start_line, end_line, "
                        + "start_column, end_column, attribution_status, provenance) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 10, 20, ?, ?, ?, ?, 'ATTRIBUTED', 'TREE_SITTER')",
                versionId, sourceFileId, sourceSymbolId, targetSymbolId, referenceKey, kind, candidateName,
                status, method, safeCandidateKeys, externalFqn, diagnosticCode, line, line, col, col + 5);
    }
}
