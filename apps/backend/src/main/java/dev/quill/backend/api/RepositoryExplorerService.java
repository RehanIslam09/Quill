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
import dev.quill.backend.persistence.jdbc.RepositoryExplorerJdbcRepository;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Application service validating inputs and orchestrating read-only queries for the
 * Repository Intelligence Explorer APIs.
 */
@Service
public class RepositoryExplorerService {

    public static final int MAX_PAGE_SIZE = 100;
    public static final int MAX_DEPENDENCY_LIMIT = 200;

    private static final Set<String> VALID_SYMBOL_KINDS = Set.of(
            "MODULE", "CLASS", "INTERFACE", "ENUM", "RECORD", "ANNOTATION",
            "METHOD", "CONSTRUCTOR", "FIELD");
    private static final Set<String> VALID_REFERENCE_STATUSES = Set.of(
            "RESOLVED", "UNRESOLVED", "AMBIGUOUS", "EXTERNAL", "UNSUPPORTED");
    private static final Set<String> VALID_REFERENCE_KINDS = Set.of(
            "IMPORT", "EXTENDS", "IMPLEMENTS", "TYPE_REF", "ANNOTATION",
            "THROWS", "CALL", "CONSTRUCTOR_CALL", "FIELD_ACCESS", "METHOD_REF");
    private static final Set<String> VALID_EDGE_TYPES = Set.of(
            "CALLS", "EXTENDS", "IMPLEMENTS", "IMPORTS", "TESTS", "DEPENDS_ON");
    private static final Set<String> VALID_DIRECTIONS = Set.of("ALL", "OUTGOING", "INCOMING");

    private final RepositoryExplorerJdbcRepository repository;

    public RepositoryExplorerService(RepositoryExplorerJdbcRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
    }

    public RepositoryDetailDto getRepositoryDetail(String repositoryId) {
        return repository.getRepositoryDetail(parseUuid(repositoryId, "repositoryId"));
    }

    public PagedResponse<RepositoryVersionDto> listVersions(String repositoryId, int page, int size) {
        validatePaging(page, size);
        return repository.listVersions(parseUuid(repositoryId, "repositoryId"), page, size);
    }

    public PagedResponse<RepositoryFileDto> listFiles(
            String repositoryId,
            String versionId,
            int page,
            int size,
            String language,
            String category,
            Boolean isTest,
            String pathPrefix) {
        validatePaging(page, size);
        UUID repoUuid = parseUuid(repositoryId, "repositoryId");
        UUID versionUuid = parseUuid(versionId, "versionId");
        String normalizedLang = normalizeLanguage(language);
        Boolean effectiveIsTest = normalizeCategoryAndIsTest(category, isTest);
        String pathPattern = toPrefixPattern(pathPrefix);
        return repository.listFiles(
                repoUuid, versionUuid, page, size, normalizedLang, effectiveIsTest, pathPattern);
    }

    public RepositoryFileDetailDto getFileDetail(String repositoryId, String versionId, String fileId) {
        return repository.getFileDetail(
                parseUuid(repositoryId, "repositoryId"),
                parseUuid(versionId, "versionId"),
                parseUuid(fileId, "fileId"));
    }

    public PagedResponse<SymbolSummaryDto> listSymbols(
            String repositoryId,
            String versionId,
            int page,
            int size,
            String fileId,
            String kind,
            String query) {
        validatePaging(page, size);
        UUID repoUuid = parseUuid(repositoryId, "repositoryId");
        UUID versionUuid = parseUuid(versionId, "versionId");
        UUID fileUuid = (fileId == null || fileId.isBlank()) ? null : parseUuid(fileId, "fileId");
        String normalizedKind = normalizeEnum(kind, VALID_SYMBOL_KINDS, "kind");
        String searchPattern = toContainsPattern(query);
        return repository.listSymbols(
                repoUuid, versionUuid, page, size, fileUuid, normalizedKind, searchPattern);
    }

    public SymbolDetailDto getSymbolDetail(String repositoryId, String versionId, String symbolId) {
        return repository.getSymbolDetail(
                parseUuid(repositoryId, "repositoryId"),
                parseUuid(versionId, "versionId"),
                parseUuid(symbolId, "symbolId"));
    }

    public SymbolReferenceSummaryDto getSymbolReferenceSummary(
            String repositoryId,
            String versionId,
            String symbolId) {
        return repository.getSymbolReferenceSummary(
                parseUuid(repositoryId, "repositoryId"),
                parseUuid(versionId, "versionId"),
                parseUuid(symbolId, "symbolId"));
    }

    public PagedResponse<SymbolReferenceDto> listSymbolReferences(
            String repositoryId,
            String versionId,
            String symbolId,
            int page,
            int size,
            String direction,
            String status,
            String kind) {
        validatePaging(page, size);
        UUID repoUuid = parseUuid(repositoryId, "repositoryId");
        UUID versionUuid = parseUuid(versionId, "versionId");
        UUID symbolUuid = parseUuid(symbolId, "symbolId");
        String normalizedDirection = normalizeDirection(direction);
        String normalizedStatus = normalizeEnum(status, VALID_REFERENCE_STATUSES, "status");
        String normalizedKind = normalizeEnum(kind, VALID_REFERENCE_KINDS, "kind");
        return repository.listSymbolReferences(
                repoUuid,
                versionUuid,
                symbolUuid,
                page,
                size,
                normalizedDirection,
                normalizedStatus,
                normalizedKind);
    }

    public SymbolDependenciesDto getSymbolDependencies(
            String repositoryId,
            String versionId,
            String symbolId,
            String direction,
            String edgeType,
            int limit) {
        if (limit < 1 || limit > MAX_DEPENDENCY_LIMIT) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and " + MAX_DEPENDENCY_LIMIT);
        }
        UUID repoUuid = parseUuid(repositoryId, "repositoryId");
        UUID versionUuid = parseUuid(versionId, "versionId");
        UUID symbolUuid = parseUuid(symbolId, "symbolId");
        String normalizedDirection = normalizeDirection(direction);
        String normalizedEdgeType = normalizeEnum(edgeType, VALID_EDGE_TYPES, "edgeType");
        return repository.getSymbolDependencies(
                repoUuid, versionUuid, symbolUuid, normalizedDirection, normalizedEdgeType, limit);
    }

    private static UUID parseUuid(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid " + fieldName + " format: " + raw);
        }
    }

    private static void validatePaging(int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        if ((long) page * size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("page and size exceed maximum supported offset");
        }
    }

    private static String normalizeLanguage(String language) {
        if (language == null || language.isBlank()) {
            return null;
        }
        return language.trim().toUpperCase(Locale.ROOT);
    }

    private static Boolean normalizeCategoryAndIsTest(String category, Boolean isTest) {
        if (category == null || category.isBlank()) {
            return isTest;
        }
        String norm = category.trim().toUpperCase(Locale.ROOT);
        Boolean fromCategory = switch (norm) {
            case "TEST", "TEST_CODE" -> Boolean.TRUE;
            case "SOURCE", "SOURCE_CODE" -> Boolean.FALSE;
            default -> throw new IllegalArgumentException("Unsupported category filter: " + category);
        };
        if (isTest != null && !isTest.equals(fromCategory)) {
            throw new IllegalArgumentException("Conflicting isTest and category filters");
        }
        return fromCategory;
    }

    private static String normalizeDirection(String direction) {
        if (direction == null || direction.isBlank()) {
            return "ALL";
        }
        String normalized = direction.trim().toUpperCase(Locale.ROOT);
        if (!VALID_DIRECTIONS.contains(normalized)) {
            throw new IllegalArgumentException("Invalid direction filter: " + direction);
        }
        return normalized;
    }

    private static String normalizeEnum(String raw, Set<String> allowed, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new IllegalArgumentException("Invalid " + fieldName + " filter: " + raw);
        }
        return normalized;
    }

    private static String toPrefixPattern(String pathPrefix) {
        if (pathPrefix == null || pathPrefix.isBlank()) {
            return null;
        }
        return escapeLike(pathPrefix.trim()) + "%";
    }

    private static String toContainsPattern(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        return "%" + escapeLike(query.trim()) + "%";
    }

    private static String escapeLike(String input) {
        return input
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
