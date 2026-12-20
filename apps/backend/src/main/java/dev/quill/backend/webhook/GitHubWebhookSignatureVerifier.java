package dev.quill.backend.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Verifies GitHub X-Hub-Signature-256 HMAC-SHA256 signatures against raw request bytes
 * using constant-time comparison. Fails closed if the webhook secret is unconfigured.
 */
@Component
public class GitHubWebhookSignatureVerifier {

    private static final String SIGNATURE_PREFIX = "sha256=";
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final byte[] secretBytes;

    public GitHubWebhookSignatureVerifier(@Value("${quill.github.webhook-secret:}") String webhookSecret) {
        this.secretBytes = (webhookSecret == null || webhookSecret.isBlank())
                ? null
                : webhookSecret.getBytes(StandardCharsets.UTF_8);
    }

    public boolean verify(byte[] rawPayload, String signatureHeader) {
        if (secretBytes == null || rawPayload == null || signatureHeader == null) {
            return false;
        }
        if (!signatureHeader.startsWith(SIGNATURE_PREFIX)) {
            return false;
        }
        String hexDigest = signatureHeader.substring(SIGNATURE_PREFIX.length());
        if (hexDigest.length() != 64) {
            return false;
        }

        byte[] providedDigest;
        try {
            providedDigest = HexFormat.of().parseHex(hexDigest);
        } catch (IllegalArgumentException ex) {
            return false;
        }

        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            byte[] expectedDigest = mac.doFinal(rawPayload);
            return MessageDigest.isEqual(expectedDigest, providedDigest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to initialize HmacSHA256", ex);
        }
    }
}
