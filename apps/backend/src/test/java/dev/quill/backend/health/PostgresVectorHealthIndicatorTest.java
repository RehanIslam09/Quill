package dev.quill.backend.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

class PostgresVectorHealthIndicatorTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldReturnUpWhenPostgresAndPgVectorArePresent() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.queryForObject("SELECT current_setting('server_version')", String.class))
                .thenReturn("17.12");
        when(jdbcTemplate.query(
                anyString(),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<String>>any()))
                .thenReturn("1.0.0");

        var indicator = new PostgresVectorHealthIndicator(jdbcTemplate);
        var health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals("17.12", health.getDetails().get("postgresVersion"));
        assertEquals("1.0.0", health.getDetails().get("pgvectorVersion"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldReturnDownWhenPgVectorIsMissing() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.queryForObject("SELECT current_setting('server_version')", String.class))
                .thenReturn("17.12");
        when(jdbcTemplate.query(
                anyString(),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<String>>any()))
                .thenReturn(null);

        var indicator = new PostgresVectorHealthIndicator(jdbcTemplate);
        var health = indicator.health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("missing", health.getDetails().get("pgvector"));
    }
}
