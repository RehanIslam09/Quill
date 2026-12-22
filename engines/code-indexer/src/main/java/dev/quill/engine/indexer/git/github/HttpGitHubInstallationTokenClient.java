package dev.quill.engine.indexer.git.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.quill.engine.indexer.git.github.GitHubAppTokenException.ErrorKind;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java {@link GitHubInstallationTokenClient} using RS256 App JWTs and the official
 * GitHub App installation access-token endpoint without persisting or logging secrets.
 */
public class HttpGitHubInstallationTokenClient implements GitHubInstallationTokenClient {

    public static final URI DEFAULT_API_BASE_URI = URI.create("https://api.github.com");

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final long JWT_CLOCK_SKEW_SECONDS = 60L;
    private static final long JWT_TTL_SECONDS = 540L;
    private static final String BEGIN_PKCS8 = "-----BEGIN PRIVATE KEY-----";
    private static final String END_PKCS8 = "-----END PRIVATE KEY-----";
    private static final String BEGIN_PKCS1 = "-----BEGIN RSA PRIVATE KEY-----";

    private final String appId;
    private final String privateKeyPath;
    private final URI apiBaseUri;
    private final HttpClient httpClient;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public HttpGitHubInstallationTokenClient(String appId, String privateKeyPath) {
        this(
                appId,
                privateKeyPath,
                DEFAULT_API_BASE_URI,
                HttpClient.newBuilder()
                        .connectTimeout(HTTP_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                Clock.systemUTC());
    }

    public HttpGitHubInstallationTokenClient(
            String appId,
            String privateKeyPath,
            URI apiBaseUri,
            HttpClient httpClient,
            Clock clock) {
        this.appId = appId != null ? appId.trim() : "";
        this.privateKeyPath = privateKeyPath != null ? privateKeyPath.trim() : "";
        this.apiBaseUri = Objects.requireNonNull(apiBaseUri, "apiBaseUri must not be null");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public boolean isConfigured() {
        return missingConfiguration().isEmpty();
    }

    @Override
    public List<String> missingConfiguration() {
        List<String> missing = new ArrayList<>();
        if (appId.isEmpty()) {
            missing.add("GITHUB_APP_ID");
        }
        if (privateKeyPath.isEmpty() || !Files.isRegularFile(Path.of(privateKeyPath))) {
            missing.add("GITHUB_APP_PRIVATE_KEY_PATH");
        }
        return List.copyOf(missing);
    }

    @Override
    public String createAppJwt() {
        if (!isConfigured()) {
            throw new GitHubAppTokenException(
                    ErrorKind.NOT_CONFIGURED,
                    "GitHub App token configuration missing: " + String.join(", ", missingConfiguration()));
        }
        PrivateKey privateKey = loadPkcs8PrivateKey(Path.of(privateKeyPath));
        try {
            long now = clock.instant().getEpochSecond();
            String headerJson = objectMapper.writeValueAsString(Map.of("alg", "RS256", "typ", "JWT"));
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iat", now - JWT_CLOCK_SKEW_SECONDS);
            claims.put("exp", now + JWT_TTL_SECONDS);
            claims.put("iss", appId);
            String payloadJson = objectMapper.writeValueAsString(claims);

            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            String signingInput = encoder.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8))
                    + "."
                    + encoder.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));

            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey);
            signature.update(signingInput.getBytes(StandardCharsets.UTF_8));
            return signingInput + "." + encoder.encodeToString(signature.sign());
        } catch (GitHubAppTokenException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_PRIVATE_KEY, "Failed to sign GitHub App JWT", ex);
        }
    }

    @Override
    public GitHubInstallationToken createInstallationAccessToken(long installationId) {
        if (installationId <= 0) {
            throw new GitHubAppTokenException(
                    ErrorKind.INSTALLATION_NOT_FOUND,
                    "GitHub installation ID must be positive");
        }
        String jwt = createAppJwt();
        URI targetUri = resolveTokenEndpoint(installationId);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(targetUri)
                .timeout(HTTP_TIMEOUT)
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer " + jwt)
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new GitHubAppTokenException(
                    ErrorKind.TRANSIENT_API_ERROR,
                    "Failed to communicate with GitHub installation token API",
                    ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new GitHubAppTokenException(
                    ErrorKind.TRANSIENT_API_ERROR,
                    "Interrupted while requesting GitHub installation access token",
                    ex);
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw classifyHttpFailure(installationId, response);
        }

        return parseTokenResponse(response.body());
    }

    private URI resolveTokenEndpoint(long installationId) {
        String base = apiBaseUri.toString().replaceAll("/+$", "");
        return URI.create(base + "/app/installations/" + installationId + "/access_tokens");
    }

    private GitHubInstallationToken parseTokenResponse(String body) {
        if (body == null || body.isBlank()) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_RESPONSE, "GitHub API returned an empty installation token response");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (IOException ex) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_RESPONSE, "GitHub API returned malformed JSON token response", ex);
        }

        String token = root.path("token").asText("");
        if (token.isBlank()) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_RESPONSE, "GitHub API response did not include an installation token");
        }

        String expiresAtRaw = root.path("expires_at").asText("");
        if (expiresAtRaw.isBlank()) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_RESPONSE, "GitHub API response did not include token expiration");
        }

        Instant expiresAt;
        try {
            expiresAt = Instant.parse(expiresAtRaw);
        } catch (DateTimeParseException ex) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_RESPONSE, "GitHub API response included invalid expires_at timestamp", ex);
        }

        if (!expiresAt.isAfter(clock.instant())) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_RESPONSE, "GitHub API returned an already-expired installation token");
        }

        return new GitHubInstallationToken(token, expiresAt);
    }

    private static GitHubAppTokenException classifyHttpFailure(
            long installationId,
            HttpResponse<String> response) {
        int status = response.statusCode();
        if (status == 401) {
            return new GitHubAppTokenException(
                    ErrorKind.AUTHENTICATION_FAILED,
                    "GitHub App authentication rejected by API (HTTP 401)");
        }
        if (status == 403) {
            boolean rateLimited = response.headers().firstValue("X-RateLimit-Remaining")
                    .map(v -> "0".equals(v.trim()))
                    .orElse(false)
                    || response.headers().firstValue("Retry-After").isPresent();
            if (rateLimited) {
                return new GitHubAppTokenException(
                        ErrorKind.RATE_LIMITED,
                        "GitHub App API rate limit exceeded (HTTP 403)");
            }
            return new GitHubAppTokenException(
                    ErrorKind.AUTHENTICATION_FAILED,
                    "GitHub App lacks permission or installation is suspended (HTTP 403)");
        }
        if (status == 404) {
            return new GitHubAppTokenException(
                    ErrorKind.INSTALLATION_NOT_FOUND,
                    "GitHub installation not found: " + installationId);
        }
        if (status == 422) {
            return new GitHubAppTokenException(
                    ErrorKind.AUTHENTICATION_FAILED,
                    "GitHub rejected installation token request (HTTP 422)");
        }
        if (status == 429) {
            return new GitHubAppTokenException(
                    ErrorKind.RATE_LIMITED,
                    "GitHub API rate limit exceeded (HTTP 429)");
        }
        if (status >= 500) {
            return new GitHubAppTokenException(
                    ErrorKind.TRANSIENT_API_ERROR,
                    "GitHub API returned server error HTTP " + status);
        }
        return new GitHubAppTokenException(
                ErrorKind.INVALID_RESPONSE,
                "GitHub installation token request failed with HTTP " + status);
    }

    private static PrivateKey loadPkcs8PrivateKey(Path keyPath) {
        if (!Files.isRegularFile(keyPath)) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_PRIVATE_KEY,
                    "GitHub App private key file does not exist");
        }
        String pemContent;
        try {
            pemContent = Files.readString(keyPath, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_PRIVATE_KEY,
                    "Failed to read GitHub App private key file",
                    ex);
        }

        if (pemContent.contains(BEGIN_PKCS1)) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_PRIVATE_KEY,
                    "GitHub App private key must be PKCS#8 PEM (BEGIN PRIVATE KEY), not PKCS#1");
        }
        if (!pemContent.contains(BEGIN_PKCS8) || !pemContent.contains(END_PKCS8)) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_PRIVATE_KEY,
                    "GitHub App private key file is missing PKCS#8 PEM delimiters");
        }

        try {
            String normalized = pemContent
                    .replace(BEGIN_PKCS8, "")
                    .replace(END_PKCS8, "")
                    .replaceAll("\\s+", "");
            byte[] decoded = Base64.getDecoder().decode(normalized);
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(decoded));
        } catch (Exception ex) {
            throw new GitHubAppTokenException(
                    ErrorKind.INVALID_PRIVATE_KEY,
                    "Failed to parse PKCS#8 RSA private key",
                    ex);
        }
    }
}
