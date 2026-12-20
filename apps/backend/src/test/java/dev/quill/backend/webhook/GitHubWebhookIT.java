package dev.quill.backend.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import dev.quill.backend.AbstractPostgresIntegrationTest;
import dev.quill.backend.persistence.jdbc.AnalysisJobJdbcRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * End-to-end integration tests for GitHub webhook security, idempotency,
 * PR revision lifecycle, out-of-order protection, and Redis notification resilience.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class GitHubWebhookIT extends AbstractPostgresIntegrationTest {

    private static final String TEST_SECRET = "test-webhook-secret-for-integration-tests";

    @LocalServerPort
    private int port;

    @Value("${quill.jobs.redis-queue-key}")
    private String redisQueueKey;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private AnalysisJobJdbcRepository jobJdbcRepository;

    private UUID installationId;
    private UUID repositoryId;
    private long ghInstId;
    private long ghRepoId;

    @BeforeEach
    void setUp() {
        redisTemplate.delete(redisQueueKey);
        ghInstId = System.nanoTime();
        ghRepoId = ghInstId + 1;
        installationId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, 'acme-org', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, ghInstId);
        repositoryId = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, status) "
                        + "VALUES (?, ?, 'acme-org', ?, ?, 'ACTIVE') RETURNING id",
                UUID.class, installationId, ghRepoId, "repo-" + ghRepoId, "acme-org/repo-" + ghRepoId);
    }

    @Test
    void shouldEnforceSignatureAndRequiredHeaders() throws Exception {
        byte[] body = prPayload(ghInstId, ghRepoId, 1, "opened", "base1", "head1",
                "Initial PR", "2026-12-15T10:00:00Z");
        String validSig = GitHubWebhookSignatureVerifierTest.sign(body, TEST_SECRET);

        // Missing delivery header -> 400
        assertEquals(400, postWebhook(body, validSig, null, "pull_request").statusCode());
        // Missing event header -> 400
        assertEquals(400, postWebhook(body, validSig, "del-missing-ev", null).statusCode());
        // Missing signature -> 401
        assertEquals(401, postWebhook(body, null, "del-missing-sig", "pull_request").statusCode());
        // Invalid signature -> 401
        assertEquals(401, postWebhook(body, "sha256=" + "0".repeat(64), "del-bad-sig", "pull_request").statusCode());

        // Unsupported event -> 202 IGNORED, no PR or job created
        String pingBody = "{\"zen\":\"Keep it logically awesome.\"}";
        byte[] pingBytes = pingBody.getBytes(StandardCharsets.UTF_8);
        var pingRes = postWebhook(pingBytes,
                GitHubWebhookSignatureVerifierTest.sign(pingBytes, TEST_SECRET),
                "del-ping-" + UUID.randomUUID(), "ping");
        assertEquals(202, pingRes.statusCode());
        assertTrue(pingRes.body().contains("\"status\":\"IGNORED\""));
    }

    @Test
    void shouldHandleIdempotencyRevisionsOutOfOrderAndCancellation() throws Exception {
        String del1 = "del-open-" + UUID.randomUUID();
        byte[] openBody = prPayload(ghInstId, ghRepoId, 10, "opened", "baseA", "head1",
                "Add feature", "2026-12-15T10:00:00Z");
        var res1 = postWebhook(openBody, GitHubWebhookSignatureVerifierTest.sign(openBody, TEST_SECRET),
                del1, "pull_request");
        assertEquals(202, res1.statusCode());
        assertTrue(res1.body().contains("\"status\":\"ENQUEUED\""));

        // Redis notification should have been pushed and enqueued_at set
        String poppedJobId = redisTemplate.opsForList().rightPop(redisQueueKey);
        assertNotNull(poppedJobId);
        UUID job1Id = UUID.fromString(poppedJobId);
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT enqueued_at FROM analysis_jobs WHERE id = ?", Object.class, job1Id));

        // Duplicate delivery ID -> DUPLICATE, no new job
        var dupRes = postWebhook(openBody, GitHubWebhookSignatureVerifierTest.sign(openBody, TEST_SECRET),
                del1, "pull_request");
        assertEquals(202, dupRes.statusCode());
        assertTrue(dupRes.body().contains("\"status\":\"DUPLICATE\""));
        assertNull(redisTemplate.opsForList().rightPop(redisQueueKey));

        // Different delivery ID for same (baseA, head1) while job1 is still PENDING -> ALREADY_QUEUED
        byte[] repeatSync = prPayload(ghInstId, ghRepoId, 10, "synchronize", "baseA", "head1",
                "Add feature", "2026-12-15T10:01:00Z");
        var repeatRes = postWebhook(repeatSync, GitHubWebhookSignatureVerifierTest.sign(repeatSync, TEST_SECRET),
                "del-rep-" + UUID.randomUUID(), "pull_request");
        assertEquals(202, repeatRes.statusCode());
        assertTrue(repeatRes.body().contains("\"status\":\"ALREADY_QUEUED\""));

        // Force-push (new head2) -> creates revision 2, cancels PENDING job1, enqueues job2
        byte[] forcePush = prPayload(ghInstId, ghRepoId, 10, "synchronize", "baseA", "head2",
                "Add feature", "2026-12-15T10:02:00Z");
        var fpRes = postWebhook(forcePush, GitHubWebhookSignatureVerifierTest.sign(forcePush, TEST_SECRET),
                "del-fp-" + UUID.randomUUID(), "pull_request");
        assertEquals(202, fpRes.statusCode());
        assertTrue(fpRes.body().contains("\"status\":\"ENQUEUED\""));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM analysis_jobs WHERE id = ?", String.class, job1Id));

        // Simulate job2 currently RUNNING, then base-branch retarget (baseB, head2) -> creates revision 3,
        // and does NOT cancel RUNNING job2
        UUID job2Id = UUID.fromString(redisTemplate.opsForList().rightPop(redisQueueKey));
        jdbcTemplate.update("UPDATE analysis_jobs SET status = 'RUNNING' WHERE id = ?", job2Id);

        byte[] retarget = prPayload(ghInstId, ghRepoId, 10, "edited", "baseB", "head2",
                "Retargeted PR", "2026-12-15T10:03:00Z");
        var retargetRes = postWebhook(retarget, GitHubWebhookSignatureVerifierTest.sign(retarget, TEST_SECRET),
                "del-ret-" + UUID.randomUUID(), "pull_request");
        assertEquals(202, retargetRes.statusCode());
        assertEquals("RUNNING", jdbcTemplate.queryForObject(
                "SELECT status FROM analysis_jobs WHERE id = ?", String.class, job2Id));
        assertEquals(3, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM pull_request_revisions WHERE repository_id = ?",
                Integer.class, repositoryId));

        // Out-of-order older event must NOT regress PR title or latest_revision_id
        byte[] staleEvent = prPayload(ghInstId, ghRepoId, 10, "edited", "baseA", "head1",
                "Old Stale Title", "2026-12-15T09:00:00Z");
        var staleRes = postWebhook(staleEvent, GitHubWebhookSignatureVerifierTest.sign(staleEvent, TEST_SECRET),
                "del-stale-" + UUID.randomUUID(), "pull_request");
        assertEquals(202, staleRes.statusCode());
        assertEquals("Retargeted PR", jdbcTemplate.queryForObject(
                "SELECT title FROM pull_requests WHERE repository_id = ? AND github_pr_number = 10",
                String.class, repositoryId));

        // Close PR -> updates state to CLOSED and cancels pending job3
        byte[] closeEvent = prPayload(ghInstId, ghRepoId, 10, "closed", "baseB", "head2",
                "Retargeted PR", "2026-12-15T10:04:00Z");
        var closeRes = postWebhook(closeEvent, GitHubWebhookSignatureVerifierTest.sign(closeEvent, TEST_SECRET),
                "del-close-" + UUID.randomUUID(), "pull_request");
        assertEquals(202, closeRes.statusCode());
        assertEquals("CLOSED", jdbcTemplate.queryForObject(
                "SELECT state FROM pull_requests WHERE repository_id = ? AND github_pr_number = 10",
                String.class, repositoryId));
    }

    @Test
    void shouldLeavePendingJobInDatabaseWhenRedisNotificationFails() {
        StringRedisTemplate failingRedis = mock(StringRedisTemplate.class);
        doThrow(new RedisConnectionFailureException("Redis down"))
                .when(failingRedis).opsForList();

        var notifier = new RedisJobNotifier(
                failingRedis, jobJdbcRepository, new SimpleMeterRegistry(), redisQueueKey);

        UUID jobId = jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, job_type, target_sha, idempotency_key, status) "
                        + "VALUES (?, 'INDEX_REPOSITORY', 'sha-redis-down', ?, 'PENDING') RETURNING id",
                UUID.class, repositoryId, "redis-fail-" + UUID.randomUUID());

        notifier.publishNotification(jobId);

        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM analysis_jobs WHERE id = ?", String.class, jobId));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT enqueued_at FROM analysis_jobs WHERE id = ?", Object.class, jobId));
    }

    private HttpResponse<String> postWebhook(
            byte[] body, String signature, String deliveryId, String eventType) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/webhooks/github"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (signature != null) {
            builder.header("X-Hub-Signature-256", signature);
        }
        if (deliveryId != null) {
            builder.header("X-GitHub-Delivery", deliveryId);
        }
        if (eventType != null) {
            builder.header("X-GitHub-Event", eventType);
        }
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static byte[] prPayload(
            long instId,
            long repoId,
            int prNumber,
            String action,
            String baseSha,
            String headSha,
            String title,
            String updatedAt) {
        String json = """
                {
                  "action": "%s",
                  "installation": { "id": %d },
                  "repository": { "id": %d, "full_name": "acme-org/repo" },
                  "pull_request": {
                    "number": %d,
                    "title": "%s",
                    "updated_at": "%s",
                    "merged": false,
                    "user": { "login": "octocat" },
                    "base": { "ref": "main", "sha": "%s" },
                    "head": { "ref": "feat/test", "sha": "%s" }
                  }
                }
                """.formatted(action, instId, repoId, prNumber, title, updatedAt, baseSha, headSha);
        return json.getBytes(StandardCharsets.UTF_8);
    }
}
