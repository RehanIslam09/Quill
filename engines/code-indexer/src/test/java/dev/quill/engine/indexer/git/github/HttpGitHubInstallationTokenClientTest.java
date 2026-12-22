package dev.quill.engine.indexer.git.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.quill.engine.indexer.git.github.GitHubAppTokenException.ErrorKind;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HttpGitHubInstallationTokenClientTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Instant FIXED_NOW = Instant.parse("2026-12-20T18:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void buildsValidRs256JwtAndParsesInstallationToken() throws Exception {
        KeyPair keyPair = generateRsaKeyPair();
        Path pemPath = writePkcs8Pem(tempDir.resolve("app.pem"), keyPair);

        AtomicReference<String> capturedMethod = new AtomicReference<>();
        AtomicReference<String> capturedPath = new AtomicReference<>();
        AtomicReference<String> capturedAuth = new AtomicReference<>();
        AtomicReference<String> capturedApiVersion = new AtomicReference<>();
        String expiresAt = "2026-12-20T19:00:00Z";

        HttpServer server = startServer(exchange -> {
            capturedMethod.set(exchange.getRequestMethod());
            capturedPath.set(exchange.getRequestURI().getPath());
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            capturedApiVersion.set(exchange.getRequestHeaders().getFirst("X-GitHub-Api-Version"));
            writeJsonResponse(
                    exchange,
                    201,
                    "{\"token\":\"ghs_secret_install_token_123\",\"expires_at\":\"" + expiresAt + "\"}",
                    List.of());
        });

        try {
            var client = new HttpGitHubInstallationTokenClient(
                    "6313251",
                    pemPath.toString(),
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    HttpClient.newHttpClient(),
                    Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

            assertTrue(client.isConfigured());
            GitHubInstallationToken result = client.createInstallationAccessToken(998877L);

            assertEquals("ghs_secret_install_token_123", result.token());
            assertEquals(Instant.parse(expiresAt), result.expiresAt());
            assertFalse(result.toString().contains("ghs_secret_install_token_123"));

            assertEquals("POST", capturedMethod.get());
            assertEquals("/app/installations/998877/access_tokens", capturedPath.get());
            assertEquals("2022-11-28", capturedApiVersion.get());
            assertTrue(capturedAuth.get().startsWith("Bearer "));

            String jwt = capturedAuth.get().substring("Bearer ".length());
            verifyJwt(jwt, keyPair, "6313251");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void handlesMissingConfigurationAndInvalidPrivateKeys() throws Exception {
        var unconfigured = new HttpGitHubInstallationTokenClient("", "");
        assertFalse(unconfigured.isConfigured());
        assertEquals(List.of("GITHUB_APP_ID", "GITHUB_APP_PRIVATE_KEY_PATH"), unconfigured.missingConfiguration());
        GitHubAppTokenException notConfiguredEx = assertThrows(
                GitHubAppTokenException.class, unconfigured::createAppJwt);
        assertEquals(ErrorKind.NOT_CONFIGURED, notConfiguredEx.getErrorKind());

        Path pkcs1Pem = tempDir.resolve("pkcs1.pem");
        Files.writeString(pkcs1Pem, "-----BEGIN RSA PRIVATE KEY-----\nabcd\n-----END RSA PRIVATE KEY-----\n");
        var pkcs1Client = new HttpGitHubInstallationTokenClient("123", pkcs1Pem.toString());
        GitHubAppTokenException pkcs1Ex = assertThrows(
                GitHubAppTokenException.class, pkcs1Client::createAppJwt);
        assertEquals(ErrorKind.INVALID_PRIVATE_KEY, pkcs1Ex.getErrorKind());

        Path corruptPem = tempDir.resolve("corrupt.pem");
        Files.writeString(corruptPem, "-----BEGIN PRIVATE KEY-----\nnot_base64!!!\n-----END PRIVATE KEY-----\n");
        var corruptClient = new HttpGitHubInstallationTokenClient("123", corruptPem.toString());
        GitHubAppTokenException corruptEx = assertThrows(
                GitHubAppTokenException.class, corruptClient::createAppJwt);
        assertEquals(ErrorKind.INVALID_PRIVATE_KEY, corruptEx.getErrorKind());
    }

    @Test
    void rejectsExpiredOrMalformedResponses() throws Exception {
        KeyPair keyPair = generateRsaKeyPair();
        Path pemPath = writePkcs8Pem(tempDir.resolve("app.pem"), keyPair);
        AtomicInteger scenario = new AtomicInteger(0);

        HttpServer server = startServer(exchange -> {
            String body = switch (scenario.getAndIncrement()) {
                case 0 -> "{\"token\":\"ghs_old\",\"expires_at\":\"2026-12-20T17:59:00Z\"}";
                case 1 -> "{\"expires_at\":\"2026-12-20T19:00:00Z\"}";
                case 2 -> "{\"token\":\"ghs_no_expiry\"}";
                case 3 -> "{\"token\":\"ghs_bad_date\",\"expires_at\":\"not-a-timestamp\"}";
                default -> "not-json";
            };
            writeJsonResponse(exchange, 201, body, List.of());
        });

        try {
            var client = new HttpGitHubInstallationTokenClient(
                    "6313251",
                    pemPath.toString(),
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    HttpClient.newHttpClient(),
                    Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

            for (int i = 0; i < 5; i++) {
                GitHubAppTokenException ex = assertThrows(
                        GitHubAppTokenException.class, () -> client.createInstallationAccessToken(42L));
                assertEquals(ErrorKind.INVALID_RESPONSE, ex.getErrorKind());
                assertFalse(ex.isRetryable());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void classifiesHttpApiErrorsWithoutLeakingSecrets() throws Exception {
        KeyPair keyPair = generateRsaKeyPair();
        Path pemPath = writePkcs8Pem(tempDir.resolve("app.pem"), keyPair);
        AtomicInteger scenario = new AtomicInteger(0);

        HttpServer server = startServer(exchange -> {
            switch (scenario.getAndIncrement()) {
                case 0 -> writeJsonResponse(exchange, 401, "{\"message\":\"Bad credentials\"}", List.of());
                case 1 -> writeJsonResponse(exchange, 403, "{\"message\":\"Suspended\"}", List.of());
                case 2 -> writeJsonResponse(
                        exchange, 403, "{\"message\":\"Rate limit\"}", List.of("X-RateLimit-Remaining:0"));
                case 3 -> writeJsonResponse(exchange, 404, "{\"message\":\"Not Found\"}", List.of());
                case 4 -> writeJsonResponse(exchange, 429, "{\"message\":\"Too many\"}", List.of());
                default -> writeJsonResponse(exchange, 503, "{\"message\":\"Unavailable\"}", List.of());
            }
        });

        try {
            var client = new HttpGitHubInstallationTokenClient(
                    "6313251",
                    pemPath.toString(),
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    HttpClient.newHttpClient(),
                    Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

            assertError(client, ErrorKind.AUTHENTICATION_FAILED, false);
            assertError(client, ErrorKind.AUTHENTICATION_FAILED, false);
            assertError(client, ErrorKind.RATE_LIMITED, true);
            assertError(client, ErrorKind.INSTALLATION_NOT_FOUND, false);
            assertError(client, ErrorKind.RATE_LIMITED, true);
            assertError(client, ErrorKind.TRANSIENT_API_ERROR, true);
        } finally {
            server.stop(0);
        }
    }

    private static void assertError(
            HttpGitHubInstallationTokenClient client,
            ErrorKind expectedKind,
            boolean expectedRetryable) {
        GitHubAppTokenException ex = assertThrows(
                GitHubAppTokenException.class, () -> client.createInstallationAccessToken(101L));
        assertEquals(expectedKind, ex.getErrorKind());
        assertEquals(expectedRetryable, ex.isRetryable());
    }

    private static void verifyJwt(String jwt, KeyPair keyPair, String expectedIss) throws Exception {
        String[] parts = jwt.split("\\.");
        assertEquals(3, parts.length);

        JsonNode header = OBJECT_MAPPER.readTree(Base64.getUrlDecoder().decode(parts[0]));
        JsonNode payload = OBJECT_MAPPER.readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertEquals("RS256", header.path("alg").asText());
        assertEquals("JWT", header.path("typ").asText());
        assertEquals(expectedIss, payload.path("iss").asText());
        assertEquals(FIXED_NOW.getEpochSecond() - 60, payload.path("iat").asLong());
        assertEquals(FIXED_NOW.getEpochSecond() + 540, payload.path("exp").asLong());

        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(keyPair.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8));
        assertTrue(verifier.verify(Base64.getUrlDecoder().decode(parts[2])));
    }

    private static KeyPair generateRsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static Path writePkcs8Pem(Path target, KeyPair keyPair) throws IOException {
        String base64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(keyPair.getPrivate().getEncoded());
        String pem = "-----BEGIN PRIVATE KEY-----\n" + base64 + "\n-----END PRIVATE KEY-----\n";
        Files.writeString(target, pem, StandardCharsets.UTF_8);
        return target;
    }

    @FunctionalInterface
    private interface ExchangeHandler {
        void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException;
    }

    private static HttpServer startServer(ExchangeHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                handler.handle(exchange);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return server;
    }

    private static void writeJsonResponse(
            com.sun.net.httpserver.HttpExchange exchange,
            int status,
            String body,
            List<String> headers) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        for (String h : headers) {
            int idx = h.indexOf(':');
            exchange.getResponseHeaders().add(h.substring(0, idx), h.substring(idx + 1));
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
