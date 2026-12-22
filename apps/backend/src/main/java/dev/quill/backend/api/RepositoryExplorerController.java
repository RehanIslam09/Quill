package dev.quill.backend.api;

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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Version-isolated read-only REST endpoints for Quill's Repository Intelligence Explorer.
 */
@RestController
@RequestMapping("/api/v1/repositories")
public class RepositoryExplorerController {

    private final RepositoryExplorerService repositoryExplorerService;

    public RepositoryExplorerController(RepositoryExplorerService repositoryExplorerService) {
        this.repositoryExplorerService = repositoryExplorerService;
    }

    @GetMapping("/{repositoryId}")
    public RepositoryDetailDto getRepositoryDetail(@PathVariable String repositoryId) {
        return repositoryExplorerService.getRepositoryDetail(repositoryId);
    }

    @GetMapping("/{repositoryId}/versions")
    public PagedResponse<RepositoryVersionDto> listVersions(
            @PathVariable String repositoryId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return repositoryExplorerService.listVersions(repositoryId, page, size);
    }

    @GetMapping("/{repositoryId}/versions/{versionId}/files")
    public PagedResponse<RepositoryFileDto> listFiles(
            @PathVariable String repositoryId,
            @PathVariable String versionId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Boolean isTest,
            @RequestParam(required = false) String pathPrefix
    ) {
        return repositoryExplorerService.listFiles(
                repositoryId,
                versionId,
                page,
                size,
                language,
                category,
                isTest,
                pathPrefix
        );
    }

    @GetMapping("/{repositoryId}/versions/{versionId}/files/{fileId}")
    public RepositoryFileDetailDto getFileDetail(
            @PathVariable String repositoryId,
            @PathVariable String versionId,
            @PathVariable String fileId
    ) {
        return repositoryExplorerService.getFileDetail(repositoryId, versionId, fileId);
    }

    @GetMapping("/{repositoryId}/versions/{versionId}/symbols")
    public PagedResponse<SymbolSummaryDto> listSymbols(
            @PathVariable String repositoryId,
            @PathVariable String versionId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String fileId,
            @RequestParam(required = false) String kind,
            @RequestParam(name = "q", required = false) String query
    ) {
        return repositoryExplorerService.listSymbols(
                repositoryId,
                versionId,
                page,
                size,
                fileId,
                kind,
                query
        );
    }

    @GetMapping("/{repositoryId}/versions/{versionId}/symbols/{symbolId}")
    public SymbolDetailDto getSymbolDetail(
            @PathVariable String repositoryId,
            @PathVariable String versionId,
            @PathVariable String symbolId
    ) {
        return repositoryExplorerService.getSymbolDetail(repositoryId, versionId, symbolId);
    }

    @GetMapping("/{repositoryId}/versions/{versionId}/symbols/{symbolId}/references/summary")
    public SymbolReferenceSummaryDto getSymbolReferenceSummary(
            @PathVariable String repositoryId,
            @PathVariable String versionId,
            @PathVariable String symbolId
    ) {
        return repositoryExplorerService.getSymbolReferenceSummary(repositoryId, versionId, symbolId);
    }

    @GetMapping("/{repositoryId}/versions/{versionId}/symbols/{symbolId}/references")
    public PagedResponse<SymbolReferenceDto> listSymbolReferences(
            @PathVariable String repositoryId,
            @PathVariable String versionId,
            @PathVariable String symbolId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(defaultValue = "ALL") String direction,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String kind
    ) {
        return repositoryExplorerService.listSymbolReferences(
                repositoryId,
                versionId,
                symbolId,
                page,
                size,
                direction,
                status,
                kind
        );
    }

    @GetMapping("/{repositoryId}/versions/{versionId}/symbols/{symbolId}/dependencies")
    public SymbolDependenciesDto getSymbolDependencies(
            @PathVariable String repositoryId,
            @PathVariable String versionId,
            @PathVariable String symbolId,
            @RequestParam(defaultValue = "ALL") String direction,
            @RequestParam(required = false) String edgeType,
            @RequestParam(defaultValue = "100") int limit
    ) {
        return repositoryExplorerService.getSymbolDependencies(
                repositoryId,
                versionId,
                symbolId,
                direction,
                edgeType,
                limit
        );
    }
}
