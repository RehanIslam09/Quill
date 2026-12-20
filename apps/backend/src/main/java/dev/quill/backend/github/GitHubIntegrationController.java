package dev.quill.backend.github;

import dev.quill.backend.github.GitHubIntegrationService.AvailableRepository;
import dev.quill.backend.github.GitHubIntegrationService.GitHubStatusResponse;
import dev.quill.backend.github.GitHubIntegrationService.SelectRepositoriesResponse;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for GitHub App onboarding, installation callback validation,
 * repository selection, and initial indexing job creation.
 */
@RestController
@RequestMapping("/api/v1/github")
public class GitHubIntegrationController {

    public record InstallUrlResponse(String installUrl) {
    }

    public record SelectRepositoriesRequest(List<Long> githubRepositoryIds) {
    }

    private final GitHubIntegrationService gitHubIntegrationService;

    public GitHubIntegrationController(GitHubIntegrationService gitHubIntegrationService) {
        this.gitHubIntegrationService = Objects.requireNonNull(
                gitHubIntegrationService, "gitHubIntegrationService must not be null");
    }

    @GetMapping("/status")
    public GitHubStatusResponse getStatus() {
        return gitHubIntegrationService.getStatus();
    }

    @GetMapping("/install-url")
    public InstallUrlResponse getInstallUrl() {
        return new InstallUrlResponse(gitHubIntegrationService.createInstallUrl());
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> handleCallback(
            @RequestParam("installation_id") long installationId,
            @RequestParam(value = "setup_action", required = false) String setupAction,
            @RequestParam("state") String state) {
        String redirectTarget = gitHubIntegrationService.handleCallback(installationId, setupAction, state);
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(redirectTarget))
                .build();
    }

    @GetMapping("/installations/{installationId}/repositories")
    public List<AvailableRepository> listInstallationRepositories(@PathVariable long installationId) {
        return gitHubIntegrationService.listInstallationRepositories(installationId);
    }

    @PostMapping("/installations/{installationId}/repositories/select")
    public SelectRepositoriesResponse selectRepositories(
            @PathVariable long installationId,
            @RequestBody SelectRepositoriesRequest request) {
        List<Long> ids = request != null ? request.githubRepositoryIds() : List.of();
        return gitHubIntegrationService.selectRepositories(installationId, ids);
    }
}
