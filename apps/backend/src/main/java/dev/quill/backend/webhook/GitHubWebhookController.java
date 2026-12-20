package dev.quill.backend.webhook;

import dev.quill.backend.webhook.GitHubWebhookService.WebhookProcessingResult;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GitHub App webhook ingress endpoint.
 * Verifies HMAC-SHA256 signatures over raw request bytes before any payload parsing or persistence.
 */
@RestController
@RequestMapping("/api/webhooks")
public class GitHubWebhookController {

    private static final Logger LOG = LoggerFactory.getLogger(GitHubWebhookController.class);

    private final GitHubWebhookSignatureVerifier signatureVerifier;
    private final GitHubWebhookService webhookService;
    private final MeterRegistry meterRegistry;

    public GitHubWebhookController(
            GitHubWebhookSignatureVerifier signatureVerifier,
            GitHubWebhookService webhookService,
            MeterRegistry meterRegistry) {
        this.signatureVerifier = Objects.requireNonNull(signatureVerifier, "signatureVerifier must not be null");
        this.webhookService = Objects.requireNonNull(webhookService, "webhookService must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    @PostMapping("/github")
    public ResponseEntity<Map<String, Object>> receiveWebhook(
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signatureHeader,
            @RequestHeader(value = "X-GitHub-Delivery", required = false) String deliveryId,
            @RequestHeader(value = "X-GitHub-Event", required = false) String eventType,
            @RequestBody(required = false) byte[] rawBody) {

        if (deliveryId == null || deliveryId.isBlank() || eventType == null || eventType.isBlank()) {
            LOG.warn("Rejected GitHub webhook with missing delivery or event header");
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", "Missing required X-GitHub-Delivery or X-GitHub-Event header"));
        }

        byte[] payloadBytes = rawBody == null ? new byte[0] : rawBody;
        if (!signatureVerifier.verify(payloadBytes, signatureHeader)) {
            meterRegistry.counter("quill.webhook.signature.rejected").increment();
            LOG.warn("Rejected GitHub webhook with invalid or missing signature deliveryId={}", deliveryId);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid or missing X-Hub-Signature-256 signature"));
        }

        WebhookProcessingResult result = webhookService.processWebhook(deliveryId, eventType, payloadBytes);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(Map.of(
                        "deliveryId", result.deliveryId(),
                        "status", result.outcome()));
    }
}
