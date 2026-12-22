package dev.quill.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.backend.health.PostgresVectorHealthIndicator;
import dev.quill.backend.health.RedisConnectivityHealthIndicator;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests verifying Spring Boot backend context startup, Flyway + Hibernate validation,
 * live Redis connectivity, and Actuator health endpoint.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class QuillBackendContextIT extends AbstractPostgresIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private PostgresVectorHealthIndicator postgresVectorHealthIndicator;

    @Autowired
    private RedisConnectivityHealthIndicator redisConnectivityHealthIndicator;

    @Test
    void shouldLoadBackendApplicationContext() {
        assertNotNull(context);
    }

    @Test
    void shouldConnectToPostgresAndVerifyPgVector() {
        var health = postgresVectorHealthIndicator.health();
        assertEquals(Status.UP, health.getStatus(), "Expected PostgreSQL + pgvector health UP: " + health.getDetails());
        assertNotNull(health.getDetails().get("postgresVersion"));
        assertNotNull(health.getDetails().get("pgvectorVersion"));
    }

    @Test
    void shouldConnectToRedisAndReceivePong() {
        var health = redisConnectivityHealthIndicator.health();
        assertEquals(Status.UP, health.getStatus(), "Expected Redis health UP: " + health.getDetails());
        assertEquals("PONG", health.getDetails().get("ping"));
    }

    @Test
    void shouldExposeActuatorHealthEndpoint() throws Exception {
        var client = HttpClient.newHttpClient();
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
                .GET()
                .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"status\":\"UP\""));
        assertTrue(response.body().contains("\"postgresVector\""));
        assertTrue(response.body().contains("\"redisConnectivity\""));
    }

    @Test
    void shouldDenyUnauthenticatedExplorerRoutesWhenPublicReadDisabled() throws Exception {
        var client = HttpClient.newHttpClient();
        String base = "http://localhost:" + port + "/api/v1/repositories/11111111-1111-1111-1111-111111111111";
        for (String path : new String[] {
                base,
                base + "/versions",
                base + "/versions/22222222-2222-2222-2222-222222222222/files",
                base + "/versions/22222222-2222-2222-2222-222222222222/symbols"
        }) {
            var request = HttpRequest.newBuilder(URI.create(path))
                    .GET()
                    .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(403, response.statusCode(), "Expected 403 for unauthenticated GET " + path);
        }
    }
}
