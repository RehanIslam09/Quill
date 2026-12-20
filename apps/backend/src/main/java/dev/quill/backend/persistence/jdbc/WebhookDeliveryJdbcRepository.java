package dev.quill.backend.persistence.jdbc;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JDBC persistence operations for idempotent GitHub webhook delivery tracking.
 */
@Repository
public class WebhookDeliveryJdbcRepository {

    private final JdbcTemplate jdbcTemplate;

    public WebhookDeliveryJdbcRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    /**
     * Inserts a new webhook delivery if github_delivery_id has not been seen before.
     *
     * @return generated delivery UUID, or empty if this delivery ID already exists
     */
    @Transactional
    public Optional<UUID> insertIfAbsent(
            String githubDeliveryId,
            String eventType,
            String action,
            String payloadHash,
            String sanitizedMetadataJson) {
        String sql = """
                INSERT INTO webhook_deliveries (
                    github_delivery_id, event_type, action, payload_hash, event_metadata, status
                )
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), 'RECEIVED')
                ON CONFLICT (github_delivery_id) DO NOTHING
                RETURNING id
                """;
        List<UUID> inserted = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                githubDeliveryId,
                eventType,
                action,
                payloadHash,
                sanitizedMetadataJson);
        return inserted.stream().findFirst();
    }

    @Transactional
    public void updateDeliveryOutcome(
            UUID deliveryId,
            String status,
            UUID installationId,
            UUID repositoryId,
            String errorMessage) {
        String sql = """
                UPDATE webhook_deliveries
                SET status = ?,
                    installation_id = COALESCE(?, installation_id),
                    repository_id = COALESCE(?, repository_id),
                    error_message = ?,
                    processed_at = now()
                WHERE id = ?
                """;
        jdbcTemplate.update(sql, status, installationId, repositoryId, errorMessage, deliveryId);
    }
}
