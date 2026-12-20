package dev.quill.workers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import dev.quill.workers.persistence.WorkerJobRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests verifying Spring Boot workers context startup, PostgreSQL connectivity,
 * and live Redis connectivity.
 */
@SpringBootTest
@ActiveProfiles("test")
class QuillWorkersContextIT extends AbstractWorkersPostgresIntegrationTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RedisConnectionFactory redisConnectionFactory;

    @Autowired
    private WorkerJobRepository workerJobRepository;

    @Test
    void shouldLoadWorkersApplicationContext() {
        assertNotNull(context);
        assertNotNull(workerJobRepository);
    }

    @Test
    void shouldConnectToRedisAndReceivePong() {
        try (var conn = redisConnectionFactory.getConnection()) {
            assertEquals("PONG", conn.ping());
        }
    }
}
