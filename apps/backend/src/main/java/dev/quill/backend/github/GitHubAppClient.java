package dev.quill.backend.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Official GitHub App REST API client using RS256 App JWTs and ephemeral
 * installation access tokens (never persisted or exposed to clients).
 */
@Component
public class GitHubAppClient {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final long STATE_TTL_SECONDS = 600L;

    public record GitHubInstallationInfo(
            long githubInstallationId,
            String accountLogin,
            String accountType) {
    }

    public record GitHubRepoInfo(
            long githubRepoId,
            String owner,
            String name,
            String fullName,
            String defaultBranch,
            String primaryLanguage,
            boolean isPrivate) {
    }

    private final String appId;
    private final String appSlug;
    private final String privateKeyPath;
    private final String clientId;
    private final String clientSecret;
    private final String frontendBaseUrl;
    private final byte[] stateSigningKey;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public GitHubAppClient(
            @Value("${quill.github.app-id:}") String appId,
            @Value("${quill.github.app-slug:}") String appSlug,
            @Value("${quill.github.private-key-path:}") String privateKeyPath,
            @Value("${quill.github.client-id:}") String clientId,
            @Value("${quill.github.client-secret:}") String clientSecret,
            @Value("${quill.github.webhook-secret:}") String webhookSecret,
            @Value("${quill.api.frontend-base-url:http://localhost:3000}") String frontendBaseUrl) {
        this.appId = appId != null ? appId.trim() : "";
        this.appSlug = appSlug != null ? appSlug.trim() : "";
        this.privateKeyPath = privateKeyPath != null ? privateKeyPath.trim() : "";
        this.clientId = clientId != null ? clientId.trim() : "";
        this.clientSecret = clientSecret != null ? clientSecret.trim() : "";
        this.frontendBaseUrl = frontendBaseUrl != null ? frontendBaseUrl.trim().replaceAll("/+$", "")
                : "http://localhost:3000";
        this.objectMapper = new ObjectMapper();
        this.httpClient = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();

        if (webhookSecret != null && !webhookSecret.isBlank()) {
            this.stateSigningKey = webhookSecret.getBytes(StandardCharsets.UTF_8);
        } else {
            byte[] randomKey = new byte[32];
            new SecureRandom().nextBytes(randomKey);
            this.stateSigningKey = randomKey;
        }
    }

    public boolean isConfigured() {
        return missingConfiguration().isEmpty();
    }

    public List<String> missingConfiguration() {
        List<String> missing = new ArrayList<>();
        if (appId.isEmpty()) {
            missing.add("GITHUB_APP_ID");
        }
        if (appSlug.isEmpty()) {
            missing.add("GITHUB_APP_SLUG");
        }
        if (privateKeyPath.isEmpty() || !Files.isRegularFile(Path.of(privateKeyPath))) {
            missing.add("GITHUB_APP_PRIVATE_KEY_PATH");
        }
        if (clientId.isEmpty()) {
            missing.add("GITHUB_CLIENT_ID");
        }
        if (clientSecret.isEmpty()) {
            missing.add("GITHUB_CLIENT_SECRET");
        }
        return List.copyOf(missing);
    }

    public String getAppSlug() {
        return appSlug;
    }

    public String getFrontendBaseUrl() {
        return frontendBaseUrl;
    }

    public String buildInstallUrl() {
        if (!isConfigured()) {
            throw new IllegalStateException(
                    "GitHub App is not configured. Missing: " + String.join(", ", missingConfiguration()));
        }
        String state = createSignedState();
        String encodedSlug = URLEncoder.encode(appSlug, StandardCharsets.UTF_8);
        String encodedState = URLEncoder.encode(state, StandardCharsets.UTF_8);
        return "https://github.com/apps/" + encodedSlug + "/installations/new?state=" + encodedState;
    }

    public String createSignedState() {
        long issuedAt = Instant.now().getEpochSecond();
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        String payload = issuedAt + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce);
        String sig = hmacHex(payload);
        return payload + "." + sig;
    }

    public boolean verifySignedState(String state) {
        if (state == null || state.isBlank()) {
            return false;
        }
        String[] parts = state.split("\\.");
        if (parts.length != 3) {
            return false;
        }
        long issuedAt;
        try {
            issuedAt = Long.parseLong(parts[0]);
        } catch (NumberFormatException ex) {
            return false;
        }
        long now = Instant.now().getEpochSecond();
        if (now - issuedAt > STATE_TTL_SECONDS || issuedAt > now + 60) {
            return false;
        }
        String expected = hmacHex(parts[0] + "." + parts[1]);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                parts[2].getBytes(StandardCharsets.UTF_8));
    }

    public GitHubInstallationInfo fetchInstallation(long installationId) {
        String jwt = createAppJwt();
        JsonNode root = sendJsonRequest(
                "GET",
                "https://api.github.com/app/installations/" + installationId,
                jwt,
                null);
        long id = root.path("id").asLong(installationId);
        JsonNode account = root.path("account");
        String login = account.path("login").asText("unknown");
        String type = account.path("type").asText("User").equalsIgnoreCase("Organization")
                ? "ORGANIZATION"
                : "USER";
        return new GitHubInstallationInfo(id, login, type);
    }

    public List<GitHubRepoInfo> listInstallationRepositories(long installationId) {
        String token = createInstallationAccessToken(installationId);
        JsonNode root = sendJsonRequest(
                "GET",
                "https://api.github.com/installation/repositories?per_page=100",
                token,
                null);
        List<GitHubRepoInfo> repos = new ArrayList<>();
        for (JsonNode r : root.path("repositories")) {
            repos.add(new GitHubRepoInfo(
                    r.path("id").asLong(),
                    r.path("owner").path("login").asText(""),
                    r.path("name").asText(""),
                    r.path("full_name").asText(""),
                    r.path("default_branch").asText("main"),
                    r.path("language").isNull() ? null : r.path("language").asText(),
                    r.path("private").asBoolean(true)));
        }
        return repos;
    }

    public String fetchBranchHeadSha(long installationId, String fullName, String branch) {
        String token = createInstallationAccessToken(installationId);
        String encodedBranch = URLEncoder.encode(branch, StandardCharsets.UTF_8).replace("+", "%20");
        JsonNode root = sendJsonRequest(
                "GET",
                "https://api.github.com/repos/" + fullName + "/git/ref/heads/" + encodedBranch,
                token,
                null);
        return root.path("object").path("sha").asText(null);
    }

    private String createInstallationAccessToken(long installationId) {
        String jwt = createAppJwt();
        JsonNode root = sendJsonRequest(
                "POST",
                "https://api.github.com/app/installations/" + installationId + "/access_tokens",
                jwt,
                "{}");
        String token = root.path("token").asText("");
        if (token.isEmpty()) {
            throw new IllegalStateException("GitHub API did not return an installation access token");
        }
        return token;
    }

    private JsonNode sendJsonRequest(String method, String url, String bearerToken, String body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(HTTP_TIMEOUT)
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer " + bearerToken)
                    .header("X-GitHub-Api-Version", "2022-11-28");
            if ("POST".equals(method)) {
                builder.POST(HttpRequest.BodyPublishers.ofString(body != null ? body : "{}"));
            } else {
                builder.GET();
            }
            HttpResponse<String> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException(
                        "GitHub API request failed with HTTP " + response.statusCode());
            }
            return objectMapper.readTree(response.body());
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to communicate with GitHub API", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("GitHub API request interrupted", ex);
        }
    }

    private String createAppJwt() {
        if (!isConfigured()) {
            throw new IllegalStateException("GitHub App is not configured");
        }
        try {
            long now = Instant.now().getEpochSecond();
            String header = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
            String payloadJson = "{\"iat\":" + (now - 60) + ",\"exp\":" + (now + 540)
                    + ",\"iss\":\"" + appId + "\"}";
            String payload = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
            String signingInput = header + "." + payload;

            PrivateKey key = loadPkcs8PrivateKey(Path.of(privateKeyPath));
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(key);
            sig.update(signingInput.getBytes(StandardCharsets.UTF_8));
            String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
            return signingInput + "." + signature;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign GitHub App JWT", ex);
        }
    }

    private static PrivateKey loadPkcs8PrivateKey(Path path) throws Exception {
        String pem = Files.readString(path, StandardCharsets.UTF_8)
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s+", "");
        byte[] decoded = Base64.getDecoder().decode(pem);
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(decoded));
    }

    private String hmacHex(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(stateSigningKey, "HmacSHA256"));
            byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(raw.length * 2);
            for (byte b : raw) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC calculation failed", ex);
        }
    }
}
