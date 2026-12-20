package dev.quill.backend.github;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.quill.backend.common.GlobalExceptionHandler;
import dev.quill.backend.github.GitHubIntegrationService.AvailableRepository;
import dev.quill.backend.github.GitHubIntegrationService.GitHubStatusResponse;
import dev.quill.backend.github.GitHubIntegrationService.SelectRepositoriesResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class GitHubIntegrationControllerTest {

    private final GitHubIntegrationService service = mock(GitHubIntegrationService.class);

    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new GitHubIntegrationController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void returnsUnconfiguredStatusAndConflictOnInstallUrl() throws Exception {
        when(service.getStatus()).thenReturn(new GitHubStatusResponse(
                false, null, List.of("GITHUB_APP_ID", "GITHUB_APP_SLUG"), List.of()));
        when(service.createInstallUrl())
                .thenThrow(new IllegalStateException("GitHub App is not configured"));

        mockMvc.perform(get("/api/v1/github/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false))
                .andExpect(jsonPath("$.missingConfiguration[0]").value("GITHUB_APP_ID"));

        mockMvc.perform(get("/api/v1/github/install-url"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Conflict"));
    }

    @Test
    void handlesCallbackRepositoryListingAndSelection() throws Exception {
        when(service.handleCallback(55L, "install", "signed-state"))
                .thenReturn("http://localhost:3000/connect?installation_id=55&setup_action=install");
        when(service.listInstallationRepositories(55L)).thenReturn(List.of(
                new AvailableRepository(1001L, "acme", "orders", "acme/orders", "main", "Java", true, false)));
        when(service.selectRepositories(55L, List.of(1001L))).thenReturn(
                new SelectRepositoriesResponse(1, 1, List.of(UUID.randomUUID())));

        mockMvc.perform(get("/api/v1/github/callback")
                        .param("installation_id", "55")
                        .param("setup_action", "install")
                        .param("state", "signed-state"))
                .andExpect(status().isFound())
                .andExpect(header().string(
                        "Location", "http://localhost:3000/connect?installation_id=55&setup_action=install"));

        mockMvc.perform(get("/api/v1/github/installations/55/repositories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].fullName").value("acme/orders"));

        mockMvc.perform(post("/api/v1/github/installations/55/repositories/select")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"githubRepositoryIds\":[1001]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repositoriesConnected").value(1))
                .andExpect(jsonPath("$.indexingJobsCreated").value(1));
    }

    @Test
    void signsAndVerifiesHmacInstallationState() {
        var client = new GitHubAppClient(
                "", "", "", "", "", "test-webhook-secret", "http://localhost:3000");
        String state = client.createSignedState();
        assertTrue(client.verifySignedState(state));
        assertFalse(client.verifySignedState(state + "tamper"));
        assertFalse(client.verifySignedState("invalid"));
    }
}
