package dev.quill.backend.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.backend.AbstractPostgresIntegrationTest;
import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.RepositorySummaryDto;
import dev.quill.backend.persistence.jdbc.RepositoryReadJdbcRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class RepositoryReadJdbcRepositoryIT extends AbstractPostgresIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RepositoryReadJdbcRepository repositoryReadJdbcRepository;

    @BeforeEach
    void clean() {
        jdbcTemplate.execute(
                "TRUNCATE TABLE symbol_references, dependency_edges, symbols, files, "
                        + "repository_versions, repositories, github_installations CASCADE");
    }

    @Test
    void aggregatesLatestVersionOnlySupportsSearchPagingAndHandlesNullVersion() {
        PagedResponse<RepositorySummaryDto> empty = repositoryReadJdbcRepository.listRepositories(0, 20, null);
        assertTrue(empty.items().isEmpty());
        assertEquals(0L, empty.totalItems());

        InvalidDataAccessApiUsageException invalidSizeException = assertThrows(
                InvalidDataAccessApiUsageException.class,
                () -> repositoryReadJdbcRepository.listRepositories(0, 101, null));
        assertTrue(invalidSizeException.getCause() instanceof IllegalArgumentException);

        UUID instId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (101, 'acme', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class);
        UUID repo1 = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, 201, 'acme', 'orders', 'acme/orders', 'ACTIVE') RETURNING id",
                UUID.class, instId);
        UUID repo2 = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, 202, 'acme', 'billing', 'acme/billing', 'ACTIVE') RETURNING id",
                UUID.class, instId);

        // Historical version for repo1 (should NOT be mixed into latest counts)
        UUID oldVer = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status, created_at) "
                        + "VALUES (?, '1111111111111111111111111111111111111111', 'READY', now() - interval '1 hour') "
                        + "RETURNING id",
                UUID.class, repo1);
        UUID oldFile = jdbcTemplate.queryForObject(
                "INSERT INTO files (repository_version_id, file_path, language, content_hash, line_count) "
                        + "VALUES (?, 'Old.java', 'JAVA', 'h0', 5) RETURNING id",
                UUID.class, oldVer);
        jdbcTemplate.update(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, qualified_name, "
                        + "simple_name, kind, resolution_source, start_line, end_line) "
                        + "VALUES (?, ?, 'java:v1:CLASS:Old', 'Old', 'Old', 'CLASS', 'TREE_SITTER', 1, 5)",
                oldVer, oldFile);

        // Latest version for repo1
        UUID newVer = jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status, indexed_at) "
                        + "VALUES (?, '2222222222222222222222222222222222222222', 'READY', now()) RETURNING id",
                UUID.class, repo1);
        UUID newFile = jdbcTemplate.queryForObject(
                "INSERT INTO files (repository_version_id, file_path, language, content_hash, line_count) "
                        + "VALUES (?, 'OrderService.java', 'JAVA', 'h1', 20) RETURNING id",
                UUID.class, newVer);
        UUID newSym = jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, qualified_name, "
                        + "simple_name, kind, resolution_source, start_line, end_line) "
                        + "VALUES (?, ?, 'java:v1:CLASS:OrderService', 'OrderService', 'OrderService', "
                        + "'CLASS', 'TREE_SITTER', 1, 20) RETURNING id",
                UUID.class, newVer, newFile);
        jdbcTemplate.update(
                "INSERT INTO symbol_references (repository_version_id, source_file_id, source_symbol_id, "
                        + "reference_key, reference_kind, candidate_target_name, resolution_status, "
                        + "resolution_method, start_byte, end_byte, start_line, end_line, "
                        + "start_column, end_column, attribution_status, provenance) "
                        + "VALUES (?, ?, ?, 'rk1', 'TYPE_REF', 'String', 'EXTERNAL', 'JAVA_LANG', "
                        + "0, 6, 1, 1, 0, 6, 'ATTRIBUTED', 'TREE_SITTER')",
                newVer, newFile, newSym);

        PagedResponse<RepositorySummaryDto> searchOrders =
                repositoryReadJdbcRepository.listRepositories(0, 10, "orders");
        assertEquals(1L, searchOrders.totalItems());
        RepositorySummaryDto ordersDto = searchOrders.items().get(0);
        assertEquals(newVer, ordersDto.latestVersionId());
        assertEquals(1L, ordersDto.fileCount());
        assertEquals(1L, ordersDto.javaFileCount());
        assertEquals(1L, ordersDto.symbolCount());
        assertEquals(1L, ordersDto.referenceCount());
        assertEquals(1L, ordersDto.externalReferenceCount());
        assertEquals(0L, ordersDto.resolvedReferenceCount());

        // repo2 has no versions yet -> null version fields
        PagedResponse<RepositorySummaryDto> searchBilling =
                repositoryReadJdbcRepository.listRepositories(0, 10, "billing");
        assertEquals(1L, searchBilling.totalItems());
        RepositorySummaryDto billingDto = searchBilling.items().get(0);
        assertNull(billingDto.latestVersionId());
        assertNull(billingDto.latestCommitSha());
        assertNull(billingDto.latestIndexStatus());
        assertEquals(0L, billingDto.fileCount());
    }
}
