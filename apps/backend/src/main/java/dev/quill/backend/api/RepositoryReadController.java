package dev.quill.backend.api;

import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.RepositorySummaryDto;
import dev.quill.backend.persistence.jdbc.RepositoryReadJdbcRepository;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only REST controller exposing persisted repository intelligence summaries.
 */
@RestController
@RequestMapping("/api/v1/repositories")
public class RepositoryReadController {

    private final RepositoryReadJdbcRepository repositoryReadJdbcRepository;

    public RepositoryReadController(RepositoryReadJdbcRepository repositoryReadJdbcRepository) {
        this.repositoryReadJdbcRepository = Objects.requireNonNull(
                repositoryReadJdbcRepository, "repositoryReadJdbcRepository must not be null");
    }

    @GetMapping
    public PagedResponse<RepositorySummaryDto> listRepositories(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q) {
        return repositoryReadJdbcRepository.listRepositories(page, size, q);
    }
}
