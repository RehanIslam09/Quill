package dev.quill.backend.api;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.PullRequestDetailDto;
import dev.quill.backend.api.dto.PullRequestSummaryDto;
import dev.quill.backend.common.GlobalExceptionHandler;
import dev.quill.backend.common.ResourceNotFoundException;
import dev.quill.backend.persistence.jdbc.PullRequestReadJdbcRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PullRequestReadControllerTest {

    private final PullRequestReadJdbcRepository prRepository = mock(PullRequestReadJdbcRepository.class);

    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new PullRequestReadController(prRepository))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void listsPullRequestsAndReturnsDetail() throws Exception {
        UUID prId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID repoId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        var summary = new PullRequestSummaryDto(
                prId, repoId, "acme/orders", 42, "Fix checkout", "dev",
                "main", "fix/checkout", "OPEN", "COMPLETED", 0L, Instant.parse("2026-12-16T10:00:00Z"));
        when(prRepository.listPullRequests(0, 20))
                .thenReturn(new PagedResponse<>(List.of(summary), 0, 20, 1L, 1));
        when(prRepository.getPullRequestDetail(prId))
                .thenReturn(new PullRequestDetailDto(summary, null, null, null, List.of()));

        mockMvc.perform(get("/api/v1/pull-requests"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].githubPrNumber").value(42));

        mockMvc.perform(get("/api/v1/pull-requests/" + prId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pullRequest.title").value("Fix checkout"));
    }

    @Test
    void returnsNotFoundAndBadRequestAppropriately() throws Exception {
        UUID missingId = UUID.fromString("99999999-9999-9999-9999-999999999999");
        when(prRepository.getPullRequestDetail(missingId))
                .thenThrow(new ResourceNotFoundException("Pull request not found"));

        mockMvc.perform(get("/api/v1/pull-requests/" + missingId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Not Found"));

        mockMvc.perform(get("/api/v1/pull-requests/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"));
    }
}
