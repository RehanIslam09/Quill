package dev.quill.backend.api;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.RepositoryDetailDto;
import dev.quill.backend.api.dto.RepositoryFileDetailDto;
import dev.quill.backend.api.dto.RepositoryFileDto;
import dev.quill.backend.api.dto.RepositoryVersionDto;
import dev.quill.backend.api.dto.SourceSpanDto;
import dev.quill.backend.api.dto.SymbolDependenciesDto;
import dev.quill.backend.api.dto.SymbolDetailDto;
import dev.quill.backend.api.dto.SymbolRefEndpointDto;
import dev.quill.backend.api.dto.SymbolReferenceDto;
import dev.quill.backend.api.dto.SymbolReferenceSummaryDto;
import dev.quill.backend.api.dto.SymbolSummaryDto;
import dev.quill.backend.common.GlobalExceptionHandler;
import dev.quill.backend.common.ResourceNotFoundException;
import dev.quill.backend.persistence.jdbc.RepositoryExplorerJdbcRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RepositoryExplorerControllerTest {

    private static final UUID REPO_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID VERSION_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID FILE_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID SYMBOL_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID TARGET_SYMBOL_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID REF_ID = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final UUID EDGE_ID = UUID.fromString("77777777-7777-7777-7777-777777777777");
    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");

    private final RepositoryExplorerJdbcRepository jdbcRepository =
            mock(RepositoryExplorerJdbcRepository.class);
    private final RepositoryExplorerService service = new RepositoryExplorerService(jdbcRepository);
    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new RepositoryExplorerController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void returnsRepositoryDetail() throws Exception {
        var dto = new RepositoryDetailDto(
                REPO_ID, "acme", "orders", "acme/orders", true, "main", "JAVA",
                "ACTIVE", "READY", VERSION_ID, "abcdef1234", NOW,
                10L, 8L, 40L, 120L, 90L, 5L, 3L, 20L, 2L, 15L);
        when(jdbcRepository.getRepositoryDetail(REPO_ID)).thenReturn(dto);

        mockMvc.perform(get("/api/v1/repositories/{repoId}", REPO_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("acme/orders"))
                .andExpect(jsonPath("$.isPrivate").value(true))
                .andExpect(jsonPath("$.edgeCount").value(15));
    }

    @Test
    void listsVersionsWithDefaults() throws Exception {
        var job = new RepositoryVersionDto.VersionAnalysisJobInfo(
                UUID.randomUUID(), "INDEX_REPOSITORY", "COMPLETED", 1, 3, null, NOW, NOW, NOW);
        var version = new RepositoryVersionDto(
                VERSION_ID, REPO_ID, "abcdef1234", "READY", NOW, NOW,
                10L, 8L, 40L, 120L, 15L, job);
        when(jdbcRepository.listVersions(REPO_ID, 0, 20))
                .thenReturn(new PagedResponse<>(List.of(version), 0, 20, 1L, 1));

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions", REPO_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].commitSha").value("abcdef1234"))
                .andExpect(jsonPath("$.items[0].latestJob.jobType").value("INDEX_REPOSITORY"));
    }

    @Test
    void listsFilesWithNormalizedFiltersAndReturnsFileDetail() throws Exception {
        var fileDto = new RepositoryFileDto(
                FILE_ID, VERSION_ID, "src/main/java/SST_2D_Arrays.java", null, "JAVA",
                "hash1", 80, false, NOW, 3L, 12L);
        when(jdbcRepository.listFiles(REPO_ID, VERSION_ID, 0, 50, "JAVA", Boolean.FALSE, "src/main/java/SST\\_2D%"))
                .thenReturn(new PagedResponse<>(List.of(fileDto), 0, 50, 1L, 1));

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/files", REPO_ID, VERSION_ID)
                        .param("language", "java")
                        .param("category", "source")
                        .param("pathPrefix", "src/main/java/SST_2D"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].filePath").value("src/main/java/SST_2D_Arrays.java"))
                .andExpect(jsonPath("$.items[0].isTest").value(false));

        var symSummary = new SymbolSummaryDto(
                SYMBOL_ID, VERSION_ID, FILE_ID, "src/main/java/SST_2D_Arrays.java", null, null,
                "k1", "com.example.Main", "Main", "com.example.Main", "CLASS", "PUBLIC",
                List.of("public"), new SourceSpanDto(1, 50, 0, 400, null, null), false, "COMPLETE");
        when(jdbcRepository.getFileDetail(REPO_ID, VERSION_ID, FILE_ID))
                .thenReturn(new RepositoryFileDetailDto(fileDto, Map.of("RESOLVED", 5L), List.of(symSummary)));

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/files/{fileId}",
                        REPO_ID, VERSION_ID, FILE_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceStatusCounts.RESOLVED").value(5))
                .andExpect(jsonPath("$.symbols[0].simpleName").value("Main"));
    }

    @Test
    void listsSymbolsAndReturnsSymbolDetail() throws Exception {
        var symSummary = new SymbolSummaryDto(
                SYMBOL_ID, VERSION_ID, FILE_ID, "Main.java", null, null,
                "k-overload-1", "com.example.Main.solve", "solve", "solve(java.lang.String)",
                "METHOD", "PUBLIC", List.of("public"),
                new SourceSpanDto(10, 20, 100, 200, null, null), false, "COMPLETE");
        when(jdbcRepository.listSymbols(REPO_ID, VERSION_ID, 0, 50, FILE_ID, "METHOD", "%solve%"))
                .thenReturn(new PagedResponse<>(List.of(symSummary), 0, 50, 1L, 1));

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/symbols", REPO_ID, VERSION_ID)
                        .param("fileId", FILE_ID.toString())
                        .param("kind", "method")
                        .param("q", "solve"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].canonicalSignature").value("solve(java.lang.String)"));

        var detail = new SymbolDetailDto(
                SYMBOL_ID, VERSION_ID, FILE_ID, "Main.java", null, null, null,
                "k-overload-1", "quill-java-sym-v1", null, "com.example.Main.solve", "solve",
                "solve(java.lang.String)", "public void solve(String s)", "METHOD", "PUBLIC",
                "TREE_SITTER", "void", List.of("public"), List.of("@Override"), List.of(),
                List.of(), List.of(), List.of("IOException"),
                new SourceSpanDto(10, 20, 100, 200, null, null), false, "COMPLETE", NOW);
        when(jdbcRepository.getSymbolDetail(REPO_ID, VERSION_ID, SYMBOL_ID)).thenReturn(detail);

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}",
                        REPO_ID, VERSION_ID, SYMBOL_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.identityVersion").value("quill-java-sym-v1"))
                .andExpect(jsonPath("$.throwsTypes[0]").value("IOException"));
    }

    @Test
    void returnsReferenceSummaryListAndDependencies() throws Exception {
        var dirCounts = new SymbolReferenceSummaryDto.DirectionReferenceCounts(
                2L, Map.of("RESOLVED", 1L, "UNRESOLVED", 1L), Map.of("CALL", 2L), Map.of("METHOD_TARGET", 1L));
        var emptyCounts = new SymbolReferenceSummaryDto.DirectionReferenceCounts(
                0L, Map.of(), Map.of(), Map.of());
        when(jdbcRepository.getSymbolReferenceSummary(REPO_ID, VERSION_ID, SYMBOL_ID))
                .thenReturn(new SymbolReferenceSummaryDto(VERSION_ID, SYMBOL_ID, dirCounts, emptyCounts));

        mockMvc.perform(get(
                "/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}/references/summary",
                REPO_ID, VERSION_ID, SYMBOL_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outgoing.total").value(2))
                .andExpect(jsonPath("$.outgoing.byResolutionStatus.UNRESOLVED").value(1));

        var sourceEndpoint = new SymbolRefEndpointDto(
                SYMBOL_ID, "k1", "com.example.Main.solve", "solve", "solve()", "METHOD",
                FILE_ID, "Main.java", 10, 20);
        var targetEndpoint = new SymbolRefEndpointDto(
                TARGET_SYMBOL_ID, "k2", "com.example.Helper.run", "run", "run()", "METHOD",
                FILE_ID, "Helper.java", 5, 12);
        var refDto = new SymbolReferenceDto(
                REF_ID, VERSION_ID, "OUTGOING", "rk1", "CALL", "RESOLVED", "METHOD_TARGET",
                "ATTRIBUTED", "TREE_SITTER", FILE_ID, "Main.java", sourceEndpoint, targetEndpoint,
                "helper", "run", 0, List.of(), null, null,
                new SourceSpanDto(14, 14, 120, 132, 8, 20), NOW);
        when(jdbcRepository.listSymbolReferences(
                REPO_ID, VERSION_ID, SYMBOL_ID, 0, 50, "OUTGOING", "RESOLVED", "CALL"))
                .thenReturn(new PagedResponse<>(List.of(refDto), 0, 50, 1L, 1));

        mockMvc.perform(get(
                "/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}/references",
                REPO_ID, VERSION_ID, SYMBOL_ID)
                        .param("direction", "outgoing")
                        .param("status", "resolved")
                        .param("kind", "call"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].resolutionStatus").value("RESOLVED"))
                .andExpect(jsonPath("$.items[0].targetSymbol.qualifiedName").value("com.example.Helper.run"));

        var edge = new SymbolDependenciesDto.SymbolDependencyEdgeDto(
                EDGE_ID, "CALLS", "AST_REFERENCE", 0.95d, 1.0d, sourceEndpoint, targetEndpoint,
                List.of(new SymbolDependenciesDto.EdgeEvidenceSpanDto(
                        REF_ID, "CALL", "METHOD_TARGET", "Main.java", 14, 14, 8, 20, "run")));
        when(jdbcRepository.getSymbolDependencies(REPO_ID, VERSION_ID, SYMBOL_ID, "ALL", null, 100))
                .thenReturn(new SymbolDependenciesDto(
                        VERSION_ID, SYMBOL_ID, sourceEndpoint, 100, false, false, List.of(edge), List.of()));

        mockMvc.perform(get(
                "/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}/dependencies",
                REPO_ID, VERSION_ID, SYMBOL_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outgoing[0].edgeType").value("CALLS"))
                .andExpect(jsonPath("$.outgoing[0].evidenceSpans[0].startLine").value(14));
        verify(jdbcRepository).getSymbolDependencies(REPO_ID, VERSION_ID, SYMBOL_ID, "ALL", null, 100);
    }

    @Test
    void rejectsInvalidUuidsPagingEnumsAndPropagatesNotFound() throws Exception {
        mockMvc.perform(get("/api/v1/repositories/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"));

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions", REPO_ID)
                        .param("size", "101"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/files", REPO_ID, VERSION_ID)
                        .param("category", "UNKNOWN"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get(
                "/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}/references",
                REPO_ID, VERSION_ID, SYMBOL_ID)
                        .param("direction", "SIDEWAYS"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get(
                "/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}/dependencies",
                REPO_ID, VERSION_ID, SYMBOL_ID)
                        .param("limit", "201"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions", REPO_ID)
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions", REPO_ID)
                        .param("size", "0"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions", REPO_ID)
                        .param("page", "2147483647")
                        .param("size", "20"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions", REPO_ID)
                        .param("page", "not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"));

        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions/{versionId}/files", REPO_ID, VERSION_ID)
                        .param("category", "TEST")
                        .param("isTest", "false"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get(
                "/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}/dependencies",
                REPO_ID, VERSION_ID, SYMBOL_ID)
                        .param("limit", "0"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(jdbcRepository);

        when(jdbcRepository.listVersions(REPO_ID, 0, 100))
                .thenReturn(new PagedResponse<>(List.of(), 0, 100, 0L, 0));
        mockMvc.perform(get("/api/v1/repositories/{repoId}/versions", REPO_ID)
                        .param("size", "100"))
                .andExpect(status().isOk());

        when(jdbcRepository.getSymbolDependencies(REPO_ID, VERSION_ID, SYMBOL_ID, "INCOMING", "CALLS", 200))
                .thenReturn(new SymbolDependenciesDto(
                        VERSION_ID, SYMBOL_ID, null, 200, false, false, List.of(), List.of()));
        mockMvc.perform(get(
                "/api/v1/repositories/{repoId}/versions/{versionId}/symbols/{symbolId}/dependencies",
                REPO_ID, VERSION_ID, SYMBOL_ID)
                        .param("direction", "incoming")
                        .param("edgeType", "calls")
                        .param("limit", "200"))
                .andExpect(status().isOk());

        when(jdbcRepository.getRepositoryDetail(REPO_ID))
                .thenThrow(new ResourceNotFoundException("Repository not found: " + REPO_ID));
        mockMvc.perform(get("/api/v1/repositories/{repoId}", REPO_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Not Found"));
    }
}
