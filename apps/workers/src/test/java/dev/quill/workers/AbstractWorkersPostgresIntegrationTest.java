package dev.quill.workers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared singleton PostgreSQL 17 + pgvector Testcontainer for workers integration tests,
 * initialized using the backend's Flyway SQL scripts.
 */
public abstract class AbstractWorkersPostgresIntegrationTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("quill")
            .withUsername("quill_dev")
            .withPassword("quill_test_password");

    static {
        POSTGRES.start();
        applyBackendMigrations();
    }

    private static void applyBackendMigrations() {
        Path migrationsDir = Path.of("..", "backend", "src", "main", "resources", "db", "migration");
        if (!Files.isDirectory(migrationsDir)) {
            migrationsDir = Path.of("apps", "backend", "src", "main", "resources", "db", "migration");
        }
        List<String> files = List.of(
                "V1__init_extensions_and_auth.sql",
                "V2__repository_snapshots_and_code_intelligence.sql",
                "V3__hybrid_retrieval_and_embeddings.sql",
                "V4__webhooks_pr_revisions_and_jobs.sql",
                "V5__review_findings_and_evidence.sql",
                "V6__semantic_symbol_identity_and_metadata.sql",
                "V7__symbol_references_and_resolution_evidence.sql",
                "V8__pr_change_sets_and_diff_hunks.sql",
                "V9__pr_change_set_hardening.sql");
        try (var conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement stmt = conn.createStatement()) {
            for (String file : files) {
                String sql = Files.readString(migrationsDir.resolve(file));
                stmt.execute(sql);
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to initialize worker test database schema", ex);
        }
    }

    @DynamicPropertySource
    static void registerPostgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }
}
