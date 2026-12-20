package dev.quill.backend.api;

import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.PullRequestDetailDto;
import dev.quill.backend.api.dto.PullRequestSummaryDto;
import dev.quill.backend.persistence.jdbc.PullRequestReadJdbcRepository;
import java.util.Objects;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only REST controller exposing persisted pull requests and their analysis status.
 */
@RestController
@RequestMapping("/api/v1/pull-requests")
public class PullRequestReadController {

    private final PullRequestReadJdbcRepository pullRequestReadJdbcRepository;

    public PullRequestReadController(PullRequestReadJdbcRepository pullRequestReadJdbcRepository) {
        this.pullRequestReadJdbcRepository = Objects.requireNonNull(
                pullRequestReadJdbcRepository, "pullRequestReadJdbcRepository must not be null");
    }

    @GetMapping
    public PagedResponse<PullRequestSummaryDto> listPullRequests(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return pullRequestReadJdbcRepository.listPullRequests(page, size);
    }

    @GetMapping("/{id}")
    public PullRequestDetailDto getPullRequest(@PathVariable String id) {
        UUID prUuid;
        try {
            prUuid = UUID.fromString(id);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid pull request ID format: " + id);
        }
        return pullRequestReadJdbcRepository.getPullRequestDetail(prUuid);
    }
}
