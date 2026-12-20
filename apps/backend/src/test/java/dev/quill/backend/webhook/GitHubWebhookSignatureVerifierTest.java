package dev.quill.backend.webhook;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class GitHubWebhookSignatureVerifierTest {

    private static final String SECRET = "super-secret-test-key";

    @Test
    void shouldAcceptValidSha256Signature() throws Exception {
        var verifier = new GitHubWebhookSignatureVerifier(SECRET);
        byte[] payload = "{\"action\":\"opened\"}".getBytes(StandardCharsets.UTF_8);
        String sig = sign(payload, SECRET);

        assertTrue(verifier.verify(payload, sig));
    }

    @Test
    void shouldRejectInvalidMissingOrMalformedSignatures() throws Exception {
        var verifier = new GitHubWebhookSignatureVerifier(SECRET);
        byte[] payload = "{\"action\":\"opened\"}".getBytes(StandardCharsets.UTF_8);
        String valid = sign(payload, SECRET);

        assertFalse(verifier.verify(payload, null));
        assertFalse(verifier.verify(payload, ""));
        assertFalse(verifier.verify(payload, "sha1=deadbeef"));
        assertFalse(verifier.verify(payload, valid.replace('a', 'b')));
        assertFalse(verifier.verify("tampered".getBytes(StandardCharsets.UTF_8), valid));
    }

    @Test
    void shouldFailClosedWhenSecretIsUnconfigured() throws Exception {
        var verifier = new GitHubWebhookSignatureVerifier("");
        byte[] payload = "{}".getBytes(StandardCharsets.UTF_8);
        assertFalse(verifier.verify(payload, sign(payload, SECRET)));
    }

    static String sign(byte[] payload, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(payload));
    }
}
