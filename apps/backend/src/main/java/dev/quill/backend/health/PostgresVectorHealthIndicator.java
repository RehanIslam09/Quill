package dev.quill.backend.health;

import java.util.Objects;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Verifies live PostgreSQL connectivity and pgvector extension availability.
 */
@Component("postgresVector")
public class PostgresVectorHealthIndicator implements HealthIndicator {

    private final JdbcTemplate jdbcTemplate;

    public PostgresVectorHealthIndicator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Override
    public Health health() {
        try {
            String pgVersion = jdbcTemplate.queryForObject("SELECT current_setting('server_version')", String.class);
            String vectorVersion = jdbcTemplate.query(
                    "SELECT extversion FROM pg_extension WHERE extname = 'vector'",
                    rs -> rs.next() ? rs.getString(1) : null);

            if (vectorVersion == null) {
                return Health.down()
                        .withDetail("postgresVersion", pgVersion)
                        .withDetail("pgvector", "missing")
                        .build();
            }

            return Health.up()
                    .withDetail("postgresVersion", pgVersion)
                    .withDetail("pgvectorVersion", vectorVersion)
                    .build();
        } catch (Exception ex) {
            return Health.down(ex).build();
        }
    }
}
