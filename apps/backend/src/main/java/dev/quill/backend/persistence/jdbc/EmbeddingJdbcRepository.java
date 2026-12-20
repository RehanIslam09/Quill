package dev.quill.backend.persistence.jdbc;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JDBC persistence operations for embedding model registration, atomic activation,
 * cross-snapshot vector copy-forward, and pgvector similarity search.
 */
@Repository
public class EmbeddingJdbcRepository {

    public record EmbeddingModelRecord(
            UUID id,
            String provider,
            String modelName,
            String modelVersion,
            int dimension,
            String status) {
    }

    public record VectorSearchMatch(
            UUID chunkId,
            String filePath,
            int startLine,
            int endLine,
            UUID symbolId,
            int tokenCount,
            double similarity) {
    }

    private final JdbcTemplate jdbcTemplate;

    public EmbeddingJdbcRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional
    public UUID registerModel(String provider, String modelName, String modelVersion, int dimension) {
        if (dimension <= 0) {
            throw new IllegalArgumentException("dimension must be > 0");
        }
        String sql = """
                INSERT INTO embedding_models (provider, model_name, model_version, dimension, status)
                VALUES (?, ?, ?, ?, 'BUILDING')
                RETURNING id
                """;
        return jdbcTemplate.queryForObject(sql, UUID.class, provider, modelName, modelVersion, dimension);
    }

    @Transactional
    public void activateModel(UUID modelId) {
        jdbcTemplate.update(
                "UPDATE embedding_models SET status = 'RETIRED' WHERE status = 'ACTIVE' AND id <> ?",
                modelId);
        int updated = jdbcTemplate.update(
                "UPDATE embedding_models SET status = 'ACTIVE', activated_at = now() WHERE id = ?",
                modelId);
        if (updated != 1) {
            throw new IllegalArgumentException("Embedding model not found: " + modelId);
        }
    }

    public Optional<EmbeddingModelRecord> findActiveModel() {
        String sql = """
                SELECT id, provider, model_name, model_version, dimension, status
                FROM embedding_models
                WHERE status = 'ACTIVE'
                """;
        List<EmbeddingModelRecord> results = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new EmbeddingModelRecord(
                        rs.getObject("id", UUID.class),
                        rs.getString("provider"),
                        rs.getString("model_name"),
                        rs.getString("model_version"),
                        rs.getInt("dimension"),
                        rs.getString("status")));
        return results.stream().findFirst();
    }

    @Transactional
    public void markChunkIndexed(UUID repositoryVersionId, UUID chunkId, UUID modelId, int dimension, float[] vector) {
        if (vector.length != dimension) {
            throw new IllegalArgumentException(
                    "Vector length " + vector.length + " does not match model dimension " + dimension);
        }
        String literal = toVectorLiteral(vector);
        String sql = """
                INSERT INTO code_embeddings (
                    repository_version_id, chunk_id, embedding_model_id,
                    embedding_dimension, status, embedding
                )
                VALUES (?, ?, ?, ?, 'INDEXED', CAST(? AS vector))
                ON CONFLICT (chunk_id, embedding_model_id) DO UPDATE
                SET status = 'INDEXED',
                    error_message = NULL,
                    embedding = CAST(? AS vector),
                    updated_at = now()
                """;
        jdbcTemplate.update(sql, repositoryVersionId, chunkId, modelId, dimension, literal, literal);
    }

    @Transactional
    public void markChunkFailed(UUID repositoryVersionId, UUID chunkId, UUID modelId, int dimension, String error) {
        String sql = """
                INSERT INTO code_embeddings (
                    repository_version_id, chunk_id, embedding_model_id,
                    embedding_dimension, status, retry_count, error_message
                )
                VALUES (?, ?, ?, ?, 'FAILED', 1, ?)
                ON CONFLICT (chunk_id, embedding_model_id) DO UPDATE
                SET status = 'FAILED',
                    retry_count = code_embeddings.retry_count + 1,
                    error_message = ?,
                    updated_at = now()
                """;
        jdbcTemplate.update(sql, repositoryVersionId, chunkId, modelId, dimension, error, error);
    }

    @Transactional
    public int copyForwardByContentHash(UUID targetRepoVersionId, UUID modelId) {
        String sql = """
                INSERT INTO code_embeddings (
                    repository_version_id, chunk_id, embedding_model_id,
                    embedding_dimension, status, embedding
                )
                SELECT
                    new_c.repository_version_id,
                    new_c.id,
                    prev_e.embedding_model_id,
                    prev_e.embedding_dimension,
                    'INDEXED',
                    prev_e.embedding
                FROM code_chunks new_c
                JOIN LATERAL (
                    SELECT ce.embedding_model_id, ce.embedding_dimension, ce.embedding
                    FROM code_chunks old_c
                    JOIN code_embeddings ce
                      ON ce.chunk_id = old_c.id
                     AND ce.repository_version_id = old_c.repository_version_id
                    WHERE old_c.content_hash = new_c.content_hash
                      AND ce.embedding_model_id = ?
                      AND ce.status = 'INDEXED'
                    LIMIT 1
                ) prev_e ON true
                WHERE new_c.repository_version_id = ?
                ON CONFLICT (chunk_id, embedding_model_id) DO NOTHING
                """;
        return jdbcTemplate.update(sql, modelId, targetRepoVersionId);
    }

    public List<VectorSearchMatch> searchSimilar(
            UUID repositoryVersionId, UUID modelId, int dimension, float[] queryVector, int topK) {
        if (queryVector.length != dimension) {
            throw new IllegalArgumentException(
                    "Query vector length " + queryVector.length + " does not match dimension " + dimension);
        }
        String literal = toVectorLiteral(queryVector);
        String sql = """
                SELECT
                    c.id AS chunk_id,
                    f.file_path,
                    c.start_line,
                    c.end_line,
                    c.symbol_id,
                    c.token_count,
                    1.0 - (ce.embedding <=> CAST(? AS vector)) AS similarity
                FROM code_embeddings ce
                JOIN code_chunks c
                  ON c.id = ce.chunk_id
                 AND c.repository_version_id = ce.repository_version_id
                JOIN files f
                  ON f.id = c.file_id
                 AND f.repository_version_id = c.repository_version_id
                WHERE ce.repository_version_id = ?
                  AND ce.embedding_model_id = ?
                  AND ce.embedding_dimension = ?
                  AND ce.status = 'INDEXED'
                ORDER BY ce.embedding <=> CAST(? AS vector)
                LIMIT ?
                """;
        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new VectorSearchMatch(
                        rs.getObject("chunk_id", UUID.class),
                        rs.getString("file_path"),
                        rs.getInt("start_line"),
                        rs.getInt("end_line"),
                        rs.getObject("symbol_id", UUID.class),
                        rs.getInt("token_count"),
                        rs.getDouble("similarity")),
                literal,
                repositoryVersionId,
                modelId,
                dimension,
                literal,
                topK);
    }

    static String toVectorLiteral(float[] vector) {
        var sb = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        sb.append(']');
        return sb.toString();
    }
}
