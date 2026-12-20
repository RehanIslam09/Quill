package dev.quill.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.RepositorySummaryDto;
import dev.quill.backend.common.GlobalExceptionHandler;
import dev.quill.backend.config.SecurityConfig;
import dev.quill.backend.persistence.jdbc.RepositoryReadJdbcRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

class RepositoryReadControllerTest {

    private final RepositoryReadJdbcRepository repositoryReadJdbcRepository =
            mock(RepositoryReadJdbcRepository.class);

    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new RepositoryReadController(repositoryReadJdbcRepository))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void listsRepositoriesWithPaginationAndSearch() throws Exception {
        UUID repoId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID versionId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        var dto = new RepositorySummaryDto(
                repoId,
                "acme/orders",
                "acme",
                "orders",
                "main",
                "JAVA",
                "ACTIVE",
                versionId,
                "abcdef1234567890",
                "READY",
                Instant.parse("2026-12-16T10:00:00Z"),
                42L,
                38L,
                210L,
                400L,
                320L,
                40L,
                10L,
                25L,
                5L);
        when(repositoryReadJdbcRepository.listRepositories(0, 20, "orders"))
                .thenReturn(new PagedResponse<>(List.of(dto), 0, 20, 1L, 1));

        mockMvc.perform(get("/api/v1/repositories")
                        .param("page", "0")
                        .param("size", "20")
                        .param("q", "orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].fullName").value("acme/orders"))
                .andExpect(jsonPath("$.items[0].symbolCount").value(210))
                .andExpect(jsonPath("$.totalItems").value(1));
    }

    @Test
    void returnsProblemDetailBadRequestOnInvalidPaging() throws Exception {
        when(repositoryReadJdbcRepository.listRepositories(0, 101, null))
                .thenThrow(new IllegalArgumentException("size must be between 1 and 100"));

        mockMvc.perform(get("/api/v1/repositories").param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"));
    }

    @Test
    void configuresExplicitCorsWithoutWildcardsOrCredentials() {
        var securityConfig = new SecurityConfig();
        CorsConfigurationSource source = securityConfig.corsConfigurationSource("http://localhost:3000, *");
        var request = new MockHttpServletRequest("GET", "/api/v1/repositories");
        CorsConfiguration cors = source.getCorsConfiguration(request);

        assertEquals(List.of("http://localhost:3000"), cors.getAllowedOrigins());
        assertEquals(List.of("GET", "POST", "OPTIONS"), cors.getAllowedMethods());
        assertFalse(Boolean.TRUE.equals(cors.getAllowCredentials()));

        var healthRequest = new MockHttpServletRequest("GET", "/actuator/health");
        CorsConfiguration healthCors = source.getCorsConfiguration(healthRequest);
        assertEquals(List.of("http://localhost:3000"), healthCors.getAllowedOrigins());
        assertEquals(List.of("GET", "OPTIONS"), healthCors.getAllowedMethods());
        assertFalse(Boolean.TRUE.equals(healthCors.getAllowCredentials()));
    }
}
