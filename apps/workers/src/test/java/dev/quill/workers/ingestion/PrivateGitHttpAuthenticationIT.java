package dev.quill.workers.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.quill.engine.indexer.git.GitCredentialProvider;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.github.CachingGitHubInstallationTokenProvider;
import dev.quill.engine.indexer.git.github.GitHubInstallationTokenClient;
import dev.quill.engine.indexer.git.github.HttpGitHubInstallationTokenClient;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.execution.WorkerJobExecutor;
import dev.quill.workers.persistence.WorkerJobRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.PacketLineOut;
import org.eclipse.jgit.transport.RefAdvertiser.PacketLineOutRefAdvertiser;
import org.eclipse.jgit.transport.UploadPack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests verifying end-to-end authenticated JGit cloning and fetching against a controlled
 * Smart HTTP Git server using GitHub App installation tokens minted from a stub GitHub API server,
 * alongside strict SSRF redirect enforcement and suspended-installation fail-closed behavior.
 */
@SpringBootTest
@ActiveProfiles("test")
class PrivateGitHttpAuthenticationIT extends AbstractWorkersPostgresIntegrationTest {

    private static final String EXPECTED_TOKEN = "ghs_it_private_install_token_001";

    @TempDir
    static Path tempRoot;

    static Path gitRepoPath;
    static Repository bareOrWorkingRepo;
    static String commitSha;
    static Path pemPath;

    static HttpServer gitHttpServer;
    static HttpServer githubApiServer;
    static int gitPort;
    static int apiPort;

    static final AtomicInteger API_TOKEN_CALLS = new AtomicInteger();
    static final AtomicInteger GIT_UNAUTHENTICATED_REJECTIONS = new AtomicInteger();
    static final List<String> GIT_AUTHENTICATED_USERNAMES = new CopyOnWriteArrayList<>();
    static final AtomicInteger GIT_TOTAL_REQUESTS = new AtomicInteger();

    @BeforeAll
    static void startTestServers() throws Exception {
        gitRepoPath = tempRoot.resolve("private-origin");
        try (Git git = Git.init().setDirectory(gitRepoPath.toFile()).call()) {
            Path pkg = gitRepoPath.resolve("src/main/java/com/priv");
            Files.createDirectories(pkg);
            Files.writeString(pkg.resolve("SecretLedger.java"), """
                    package com.priv;
                    public class SecretLedger {
                        public int balance() {
                            return 42;
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            commitSha = git.commit().setMessage("private commit")
                    .setAuthor("dev", "dev@quill.dev").call().getId().name();
        }
        bareOrWorkingRepo = Git.open(gitRepoPath.toFile()).getRepository();

        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(2048);
        KeyPair pair = keyGen.generateKeyPair();
        String base64Key = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(pair.getPrivate().getEncoded());
        pemPath = tempRoot.resolve("github-app-test.pem");
        Files.writeString(
                pemPath,
                "-----BEGIN PRIVATE KEY-----\n" + base64Key + "\n-----END PRIVATE KEY-----\n",
                StandardCharsets.UTF_8);

        githubApiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        githubApiServer.createContext("/", exchange -> {
            try {
                if ("POST".equals(exchange.getRequestMethod())
                        && exchange.getRequestURI().getPath().matches("^/app/installations/\\d+/access_tokens$")) {
                    API_TOKEN_CALLS.incrementAndGet();
                    String expiresAt = Instant.now().plusSeconds(3600).toString();
                    byte[] payload = ("{\"token\":\"" + EXPECTED_TOKEN + "\",\"expires_at\":\""
                            + expiresAt + "\"}").getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(201, payload.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload);
                    }
                } else {
                    exchange.sendResponseHeaders(404, -1);
                }
            } finally {
                exchange.close();
            }
        });
        githubApiServer.start();
        apiPort = githubApiServer.getAddress().getPort();

        gitHttpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gitHttpServer.createContext("/", PrivateGitHttpAuthenticationIT::handleGitHttpRequest);
        gitHttpServer.start();
        gitPort = gitHttpServer.getAddress().getPort();
    }

    @AfterAll
    static void stopTestServers() {
        if (gitHttpServer != null) {
            gitHttpServer.stop(0);
        }
        if (githubApiServer != null) {
            githubApiServer.stop(0);
        }
        if (bareOrWorkingRepo != null) {
            bareOrWorkingRepo.close();
        }
    }

    private static void handleGitHttpRequest(HttpExchange exchange) throws IOException {
        try {
            GIT_TOTAL_REQUESTS.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/priv-org/redirect-ssrf.git")) {
                exchange.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data/");
                exchange.sendResponseHeaders(302, -1);
                return;
            }

            if (!isAuthorized(exchange)) {
                GIT_UNAUTHENTICATED_REJECTIONS.incrementAndGet();
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"Quill Test Git\"");
                exchange.sendResponseHeaders(401, -1);
                return;
            }

            if ("GET".equals(exchange.getRequestMethod()) && path.endsWith("/info/refs")) {
                var out = new ByteArrayOutputStream();
                var pckOut = new PacketLineOut(out);
                pckOut.writeString("# service=git-upload-pack\n");
                pckOut.end();
                var uploadPack = new UploadPack(bareOrWorkingRepo);
                uploadPack.setBiDirectionalPipe(false);
                uploadPack.sendAdvertisedRefs(new PacketLineOutRefAdvertiser(pckOut));
                byte[] bytes = out.toByteArray();
                exchange.getResponseHeaders().add("Content-Type", "application/x-git-upload-pack-advertisement");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }

            if ("POST".equals(exchange.getRequestMethod()) && path.endsWith("/git-upload-pack")) {
                var out = new ByteArrayOutputStream();
                var uploadPack = new UploadPack(bareOrWorkingRepo);
                uploadPack.setBiDirectionalPipe(false);
                String encoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
                try (InputStream rawBody = exchange.getRequestBody();
                        InputStream reqBody = encoding != null && encoding.toLowerCase().contains("gzip")
                                ? new GZIPInputStream(rawBody)
                                : rawBody) {
                    uploadPack.upload(reqBody, out, null);
                }
                byte[] bytes = out.toByteArray();
                exchange.getResponseHeaders().add("Content-Type", "application/x-git-upload-pack-result");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }

            exchange.sendResponseHeaders(404, -1);
        } finally {
            exchange.close();
        }
    }

    private static boolean isAuthorized(HttpExchange exchange) {
        String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
        if (authHeader == null || !authHeader.startsWith("Basic ")) {
            return false;
        }
        String decoded = new String(
                Base64.getDecoder().decode(authHeader.substring("Basic ".length()).trim()),
                StandardCharsets.UTF_8);
        int sep = decoded.indexOf(':');
        if (sep < 0) {
            return false;
        }
        String user = decoded.substring(0, sep);
        String pass = decoded.substring(sep + 1);
        if ("x-access-token".equals(user) && EXPECTED_TOKEN.equals(pass)) {
            GIT_AUTHENTICATED_USERNAMES.add(user);
            return true;
        }
        return false;
    }

    @TestConfiguration
    static class TestAuthConfig {

        @Bean
        @Primary
        RemoteRepositoryValidator localHttpValidator() {
            return new RemoteRepositoryValidator(true) {
                @Override
                public URI validateRemoteUri(String rawUrl) {
                    URI parsed = URI.create(rawUrl);
                    if ("http".equalsIgnoreCase(parsed.getScheme())
                            && "127.0.0.1".equals(parsed.getHost())
                            && parsed.getPort() == gitPort) {
                        return parsed;
                    }
                    return super.validateRemoteUri(rawUrl);
                }
            };
        }

        @Bean
        @Primary
        GitHubInstallationTokenClient testTokenClient() {
            var delegate = new HttpGitHubInstallationTokenClient(
                    "6313251",
                    pemPath.toString(),
                    URI.create("http://127.0.0.1:" + apiPort),
                    HttpClient.newHttpClient(),
                    Clock.systemUTC());
            return new CachingGitHubInstallationTokenProvider(delegate);
        }

        @Bean
        @Primary
        GitCredentialProvider testGitCredentialProvider(
                WorkerJobRepository jobRepository,
                GitHubInstallationTokenClient tokenClient,
                RemoteRepositoryValidator validator,
                MeterRegistry meterRegistry) {
            return new GitHubAppCredentialProvider(
                    jobRepository, tokenClient, validator, meterRegistry, Set.of("127.0.0.1"), false);
        }

        @Bean
        @Primary
        RemoteUrlResolver testRemoteUrlResolver() {
            return fullName -> "http://127.0.0.1:" + gitPort + "/" + fullName + ".git";
        }
    }

    @Value("${quill.jobs.redis-queue-key}")
    private String redisQueueKey;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private WorkerJobExecutor jobExecutor;

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM analysis_jobs");
        redisTemplate.delete(redisQueueKey);
        API_TOKEN_CALLS.set(0);
        GIT_UNAUTHENTICATED_REJECTIONS.set(0);
        GIT_AUTHENTICATED_USERNAMES.clear();
        GIT_TOTAL_REQUESTS.set(0);
    }

    @Test
    void clonesAndRefetchesPrivateRepoWithInstallationTokenAndReusesCache() {
        long ghInstId = System.nanoTime();
        UUID instId = insertInstallation(ghInstId, "ACTIVE");
        UUID repoId = insertRepository(instId, "priv-org", "private-app-" + ghInstId, true);
        UUID versionId = insertVersion(repoId, commitSha);
        UUID firstJobId = insertIndexJob(repoId, versionId, commitSha);

        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(firstJobId)).isEqualTo("COMPLETED");
        assertThat(fetchVersionStatus(versionId)).isEqualTo("READY");

        Integer symbolCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbols WHERE repository_version_id = ? AND simple_name = 'SecretLedger'",
                Integer.class, versionId);
        assertThat(symbolCount).isEqualTo(1);
        assertThat(API_TOKEN_CALLS.get()).isEqualTo(1);
        assertThat(GIT_AUTHENTICATED_USERNAMES).isNotEmpty();
        assertThat(GIT_AUTHENTICATED_USERNAMES).containsOnly("x-access-token");

        // Second run exercises fetchUpdates on reused workspace AND reuses cached installation token
        UUID secondJobId = insertIndexJob(repoId, versionId, commitSha);
        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(secondJobId)).isEqualTo("COMPLETED");
        assertThat(API_TOKEN_CALLS.get()).isEqualTo(1);
    }

    @Test
    void failsClosedForInactiveInstallationOnPrivateRepository() {
        long ghInstId = System.nanoTime();
        UUID instId = insertInstallation(ghInstId, "SUSPENDED");
        UUID repoId = insertRepository(instId, "priv-org", "suspended-app-" + ghInstId, true);
        UUID versionId = insertVersion(repoId, commitSha);
        UUID jobId = insertIndexJob(repoId, versionId, commitSha);

        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(jobId)).isEqualTo("FAILED");
        assertThat(fetchAttempts(jobId)).isEqualTo(1);
        assertThat(fetchVersionStatus(versionId)).isEqualTo("FAILED");
        assertThat(API_TOKEN_CALLS.get()).isZero();
        assertThat(GIT_TOTAL_REQUESTS.get()).isZero();
    }

    @Test
    void blocksSsrfRedirectToMetadataIpBeforeSendingCredentials() {
        long ghInstId = System.nanoTime();
        UUID instId = insertInstallation(ghInstId, "ACTIVE");
        UUID repoId = insertRepository(instId, "priv-org", "redirect-ssrf", true);
        UUID versionId = insertVersion(repoId, commitSha);
        UUID jobId = insertIndexJob(repoId, versionId, commitSha);

        assertThat(jobExecutor.processNextAvailableJob()).isTrue();
        assertThat(fetchJobStatus(jobId)).isEqualTo("FAILED");
        assertThat(fetchAttempts(jobId)).isEqualTo(1);
        assertThat(fetchVersionStatus(versionId)).isEqualTo("FAILED");
    }

    private UUID insertInstallation(long ghInstId, String status) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, ?, 'ORGANIZATION', ?) RETURNING id",
                UUID.class, ghInstId, "priv-org-" + ghInstId, status);
    }

    private UUID insertRepository(UUID instId, String owner, String name, boolean isPrivate) {
        long ghRepoId = System.nanoTime();
        return jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, "
                        + "is_private, status) VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE') "
                        + "ON CONFLICT (full_name) DO UPDATE SET installation_id = EXCLUDED.installation_id, "
                        + "is_private = EXCLUDED.is_private, status = 'ACTIVE' RETURNING id",
                UUID.class, instId, ghRepoId, owner, name, owner + "/" + name, isPrivate);
    }

    private UUID insertVersion(UUID repoId, String sha) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status) "
                        + "VALUES (?, ?, 'PENDING') RETURNING id",
                UUID.class, repoId, sha);
    }

    private UUID insertIndexJob(UUID repoId, UUID versionId, String sha) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status, max_attempts) "
                        + "VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, 'PENDING', 3) RETURNING id",
                UUID.class, repoId, versionId, sha, "priv-idem-" + UUID.randomUUID());
    }

    private String fetchJobStatus(UUID jobId) {
        return jdbcTemplate.queryForObject("SELECT status FROM analysis_jobs WHERE id = ?", String.class, jobId);
    }

    private int fetchAttempts(UUID jobId) {
        return jdbcTemplate.queryForObject(
                "SELECT attempt_count FROM analysis_jobs WHERE id = ?", Integer.class, jobId);
    }

    private String fetchVersionStatus(UUID versionId) {
        return jdbcTemplate.queryForObject(
                "SELECT index_status FROM repository_versions WHERE id = ?", String.class, versionId);
    }
}
