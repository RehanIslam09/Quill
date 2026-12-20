package dev.quill.backend.webhook;

import dev.quill.backend.persistence.jdbc.WebhookDeliveryJdbcRepository;
import dev.quill.backend.persistence.jpa.entity.GitHubInstallationEntity;
import dev.quill.backend.persistence.jpa.entity.PullRequestEntity;
import dev.quill.backend.persistence.jpa.entity.PullRequestRevisionEntity;
import dev.quill.backend.persistence.jpa.entity.RepositoryEntity;
import dev.quill.backend.persistence.jpa.repository.GitHubInstallationJpaRepository;
import dev.quill.backend.persistence.jpa.repository.PullRequestJpaRepository;
import dev.quill.backend.persistence.jpa.repository.PullRequestRevisionJpaRepository;
import dev.quill.backend.persistence.jpa.repository.RepositoryJpaRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Processes verified GitHub webhook events transactionally:
 * records idempotent deliveries, validates installations/repositories,
 * maintains immutable PR revisions with out-of-order protection,
 * creates durable ANALYZE_PR jobs, and schedules after-commit Redis notifications.
 */
@Service
public class GitHubWebhookService {

    public record WebhookProcessingResult(String deliveryId, String outcome, UUID jobId) {
    }

    private static final Logger LOG = LoggerFactory.getLogger(GitHubWebhookService.class);
    private static final Set<String> SUPPORTED_PR_ACTIONS = Set.of(
            "opened", "synchronize", "reopened", "edited", "closed");
    private static final Set<String> ANALYZABLE_PR_ACTIONS = Set.of(
            "opened", "synchronize", "reopened", "edited");

    private final ObjectMapper objectMapper;
    private final WebhookDeliveryJdbcRepository deliveryRepository;
    private final GitHubInstallationJpaRepository installationRepository;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final PullRequestJpaRepository pullRequestRepository;
    private final PullRequestRevisionJpaRepository revisionRepository;
    private final JdbcTemplate jdbcTemplate;
    private final RedisJobNotifier redisJobNotifier;
    private final MeterRegistry meterRegistry;

    public GitHubWebhookService(
            ObjectMapper objectMapper,
            WebhookDeliveryJdbcRepository deliveryRepository,
            GitHubInstallationJpaRepository installationRepository,
            RepositoryJpaRepository repositoryJpaRepository,
            PullRequestJpaRepository pullRequestRepository,
            PullRequestRevisionJpaRepository revisionRepository,
            JdbcTemplate jdbcTemplate,
            RedisJobNotifier redisJobNotifier,
            MeterRegistry meterRegistry) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.deliveryRepository = Objects.requireNonNull(deliveryRepository, "deliveryRepository must not be null");
        this.installationRepository = Objects.requireNonNull(
                installationRepository, "installationRepository must not be null");
        this.repositoryJpaRepository = Objects.requireNonNull(
                repositoryJpaRepository, "repositoryJpaRepository must not be null");
        this.pullRequestRepository = Objects.requireNonNull(
                pullRequestRepository, "pullRequestRepository must not be null");
        this.revisionRepository = Objects.requireNonNull(revisionRepository, "revisionRepository must not be null");
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.redisJobNotifier = Objects.requireNonNull(redisJobNotifier, "redisJobNotifier must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    @Transactional
    public WebhookProcessingResult processWebhook(String deliveryId, String eventType, byte[] rawPayload) {
        meterRegistry.counter("quill.webhook.received", "event", eventType).increment();
        JsonNode root = parseJson(rawPayload);
        String action = textOrNull(root, "action");
        String payloadHash = sha256Hex(rawPayload);
        String sanitizedMetadata = buildSanitizedMetadata(eventType, action, root);

        Optional<UUID> insertedId = deliveryRepository.insertIfAbsent(
                deliveryId, eventType, action, payloadHash, sanitizedMetadata);
        if (insertedId.isEmpty()) {
            meterRegistry.counter("quill.webhook.duplicate", "event", eventType).increment();
            LOG.info("Duplicate GitHub webhook delivery ignored deliveryId={} event={}", deliveryId, eventType);
            return new WebhookProcessingResult(deliveryId, "DUPLICATE", null);
        }
        UUID deliveryUuid = insertedId.get();

        if (!"pull_request".equals(eventType) || action == null || !SUPPORTED_PR_ACTIONS.contains(action)) {
            meterRegistry.counter("quill.webhook.unsupported", "event", eventType).increment();
            deliveryRepository.updateDeliveryOutcome(deliveryUuid, "IGNORED", null, null, null);
            LOG.info("Unsupported GitHub webhook event ignored deliveryId={} event={} action={}",
                    deliveryId, eventType, action);
            return new WebhookProcessingResult(deliveryId, "IGNORED", null);
        }

        Long githubInstallationId = longOrNull(root.path("installation"), "id");
        Long githubRepoId = longOrNull(root.path("repository"), "id");
        if (githubInstallationId == null || githubRepoId == null) {
            deliveryRepository.updateDeliveryOutcome(
                    deliveryUuid, "FAILED", null, null, "Missing installation.id or repository.id");
            throw new IllegalArgumentException("Webhook payload missing installation.id or repository.id");
        }

        Optional<GitHubInstallationEntity> installationOpt = installationRepository
                .findByGithubInstallationId(githubInstallationId);
        Optional<RepositoryEntity> repoOpt = repositoryJpaRepository.findByGithubRepoId(githubRepoId);

        if (installationOpt.isEmpty() || repoOpt.isEmpty()) {
            deliveryRepository.updateDeliveryOutcome(
                    deliveryUuid, "IGNORED", null, null, "Unregistered installation or repository");
            LOG.warn("Webhook for unregistered installation={} or repository={} ignored deliveryId={}",
                    githubInstallationId, githubRepoId, deliveryId);
            return new WebhookProcessingResult(deliveryId, "IGNORED", null);
        }

        GitHubInstallationEntity installation = installationOpt.get();
        RepositoryEntity repository = repoOpt.get();
        if (!"ACTIVE".equals(installation.getStatus())
                || !"ACTIVE".equals(repository.getStatus())
                || !repository.getInstallationId().equals(installation.getId())) {
            deliveryRepository.updateDeliveryOutcome(
                    deliveryUuid, "IGNORED", installation.getId(), repository.getId(),
                    "Inactive installation/repository or installation mismatch");
            LOG.warn("Webhook for inactive or mismatched repositoryId={} ignored deliveryId={}",
                    repository.getId(), deliveryId);
            return new WebhookProcessingResult(deliveryId, "IGNORED", null);
        }

        JsonNode prNode = root.path("pull_request");
        Integer prNumber = intOrNull(prNode, "number");
        String title = textOrNull(prNode, "title");
        String author = textOrNull(prNode.path("user"), "login");
        String baseBranch = textOrNull(prNode.path("base"), "ref");
        String baseSha = textOrNull(prNode.path("base"), "sha");
        String headBranch = textOrNull(prNode.path("head"), "ref");
        String headSha = textOrNull(prNode.path("head"), "sha");
        Instant eventUpdatedAt = parseInstantOrNull(textOrNull(prNode, "updated_at"));

        if (prNumber == null || title == null || author == null
                || baseBranch == null || baseSha == null || headBranch == null || headSha == null) {
            deliveryRepository.updateDeliveryOutcome(
                    deliveryUuid, "FAILED", installation.getId(), repository.getId(),
                    "Incomplete pull_request payload metadata");
            throw new IllegalArgumentException("Incomplete pull_request metadata in webhook payload");
        }

        PullRequestEntity pr = upsertPullRequest(
                repository.getId(), prNumber, title, author, baseBranch, headBranch, action, eventUpdatedAt);

        boolean isOutOfOrder = eventUpdatedAt != null && pr.getUpdatedAt() != null
                && eventUpdatedAt.isBefore(pr.getUpdatedAt());

        RevisionResolution revisionResult = resolveOrCreateRevision(
                pr.getId(), repository.getId(), baseSha, headSha);

        if (!isOutOfOrder) {
            updatePullRequestStateAndLatestRevision(
                    pr.getId(), title, baseBranch, headBranch,
                    resolvePrState(action, prNode), revisionResult.revisionId(), eventUpdatedAt);
        } else {
            LOG.info("Out-of-order PR webhook detected; preserved newer PR state prId={} deliveryId={}",
                    pr.getId(), deliveryId);
        }

        if ("closed".equals(action)) {
            if (!isOutOfOrder) {
                cancelSupersededPendingJobs(pr.getId(), null);
            }
            deliveryRepository.updateDeliveryOutcome(
                    deliveryUuid, "ENQUEUED", installation.getId(), repository.getId(), null);
            return new WebhookProcessingResult(deliveryId, "PROCESSED_CLOSED", null);
        }

        if (isOutOfOrder && !revisionResult.created()) {
            deliveryRepository.updateDeliveryOutcome(
                    deliveryUuid, "IGNORED", installation.getId(), repository.getId(),
                    "Out-of-order delivery for existing revision");
            return new WebhookProcessingResult(deliveryId, "IGNORED", null);
        }

        if (!ANALYZABLE_PR_ACTIONS.contains(action)) {
            deliveryRepository.updateDeliveryOutcome(
                    deliveryUuid, "IGNORED", installation.getId(), repository.getId(), null);
            return new WebhookProcessingResult(deliveryId, "IGNORED", null);
        }

        if (!isOutOfOrder) {
            cancelSupersededPendingJobs(pr.getId(), revisionResult.revisionId());
        }

        String idempotencyKey = "analyze-pr:" + repository.getId() + ":" + revisionResult.revisionId();
        Optional<UUID> jobIdOpt = insertAnalysisJobIfActiveAbsent(
                repository.getId(), revisionResult.revisionId(), deliveryUuid, headSha, idempotencyKey);

        deliveryRepository.updateDeliveryOutcome(
                deliveryUuid, "ENQUEUED", installation.getId(), repository.getId(), null);

        if (jobIdOpt.isPresent()) {
            UUID jobId = jobIdOpt.get();
            meterRegistry.counter("quill.job.created", "jobType", "ANALYZE_PR").increment();
            LOG.info("Created ANALYZE_PR jobId={} revisionId={} deliveryId={}",
                    jobId, revisionResult.revisionId(), deliveryId);
            redisJobNotifier.notifyAfterCommit(jobId);
            return new WebhookProcessingResult(deliveryId, "ENQUEUED", jobId);
        }

        LOG.info("Active ANALYZE_PR job already exists for revisionId={} deliveryId={}",
                revisionResult.revisionId(), deliveryId);
        return new WebhookProcessingResult(deliveryId, "ALREADY_QUEUED", null);
    }

    private PullRequestEntity upsertPullRequest(
            UUID repositoryId,
            int prNumber,
            String title,
            String author,
            String baseBranch,
            String headBranch,
            String action,
            Instant eventUpdatedAt) {
        Optional<PullRequestEntity> existing = pullRequestRepository
                .findByRepositoryIdAndGithubPrNumber(repositoryId, prNumber);
        if (existing.isPresent()) {
            return existing.get();
        }
        String initialState = "closed".equals(action) ? "CLOSED" : "OPEN";
        Timestamp ts = Timestamp.from(eventUpdatedAt != null ? eventUpdatedAt : Instant.now());
        jdbcTemplate.update(
                """
                INSERT INTO pull_requests (
                    repository_id, github_pr_number, title, author, base_branch, head_branch, state, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (repository_id, github_pr_number) DO NOTHING
                """,
                repositoryId, prNumber, title, author, baseBranch, headBranch, initialState, ts);
        return pullRequestRepository.findByRepositoryIdAndGithubPrNumber(repositoryId, prNumber)
                .orElseThrow(() -> new IllegalStateException("Failed to upsert pull request #" + prNumber));
    }

    private record RevisionResolution(UUID revisionId, boolean created) {
    }

    private RevisionResolution resolveOrCreateRevision(
            UUID pullRequestId, UUID repositoryId, String baseSha, String headSha) {
        Optional<PullRequestRevisionEntity> existing = revisionRepository
                .findByPullRequestIdAndBaseShaAndHeadSha(pullRequestId, baseSha, headSha);
        if (existing.isPresent()) {
            meterRegistry.counter("quill.pr.revision.reused").increment();
            LOG.info("Reused existing PR revisionId={} pullRequestId={}", existing.get().getId(), pullRequestId);
            return new RevisionResolution(existing.get().getId(), false);
        }

        Integer nextRevNum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(revision_number), 0) + 1 FROM pull_request_revisions WHERE pull_request_id = ?",
                Integer.class,
                pullRequestId);

        List<UUID> inserted = jdbcTemplate.query(
                """
                INSERT INTO pull_request_revisions (
                    pull_request_id, repository_id, revision_number, base_sha, head_sha
                )
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (pull_request_id, base_sha, head_sha) DO NOTHING
                RETURNING id
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                pullRequestId, repositoryId, nextRevNum, baseSha, headSha);

        if (!inserted.isEmpty()) {
            UUID revId = inserted.get(0);
            meterRegistry.counter("quill.pr.revision.created").increment();
            LOG.info("Created PR revisionId={} pullRequestId={} revisionNumber={}",
                    revId, pullRequestId, nextRevNum);
            return new RevisionResolution(revId, true);
        }

        UUID concurrentId = revisionRepository
                .findByPullRequestIdAndBaseShaAndHeadSha(pullRequestId, baseSha, headSha)
                .orElseThrow()
                .getId();
        meterRegistry.counter("quill.pr.revision.reused").increment();
        return new RevisionResolution(concurrentId, false);
    }

    private void updatePullRequestStateAndLatestRevision(
            UUID prId,
            String title,
            String baseBranch,
            String headBranch,
            String state,
            UUID latestRevisionId,
            Instant eventUpdatedAt) {
        Timestamp ts = Timestamp.from(eventUpdatedAt != null ? eventUpdatedAt : Instant.now());
        jdbcTemplate.update(
                """
                UPDATE pull_requests
                SET title = ?,
                    base_branch = ?,
                    head_branch = ?,
                    state = ?,
                    latest_revision_id = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                title, baseBranch, headBranch, state, latestRevisionId, ts, prId);
    }

    private void cancelSupersededPendingJobs(UUID pullRequestId, UUID activeRevisionId) {
        if (activeRevisionId == null) {
            jdbcTemplate.update(
                    """
                    UPDATE analysis_jobs
                    SET status = 'CANCELLED',
                        completed_at = now()
                    WHERE pull_request_revision_id IN (
                        SELECT id FROM pull_request_revisions WHERE pull_request_id = ?
                    )
                      AND status = 'PENDING'
                    """,
                    pullRequestId);
        } else {
            jdbcTemplate.update(
                    """
                    UPDATE analysis_jobs
                    SET status = 'CANCELLED',
                        completed_at = now()
                    WHERE pull_request_revision_id IN (
                        SELECT id FROM pull_request_revisions
                        WHERE pull_request_id = ? AND id <> ?
                    )
                      AND status = 'PENDING'
                    """,
                    pullRequestId, activeRevisionId);
        }
    }

    private Optional<UUID> insertAnalysisJobIfActiveAbsent(
            UUID repositoryId,
            UUID revisionId,
            UUID deliveryId,
            String targetSha,
            String idempotencyKey) {
        List<UUID> inserted = jdbcTemplate.query(
                """
                INSERT INTO analysis_jobs (
                    repository_id, pull_request_revision_id, webhook_delivery_id,
                    job_type, target_sha, idempotency_key, status
                )
                VALUES (?, ?, ?, 'ANALYZE_PR', ?, ?, 'PENDING')
                ON CONFLICT (idempotency_key) WHERE status IN ('PENDING', 'RUNNING') DO NOTHING
                RETURNING id
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                repositoryId, revisionId, deliveryId, targetSha, idempotencyKey);
        return inserted.stream().findFirst();
    }

    private String resolvePrState(String action, JsonNode prNode) {
        if ("closed".equals(action)) {
            return prNode.path("merged").asBoolean(false) ? "MERGED" : "CLOSED";
        }
        return "OPEN";
    }

    private JsonNode parseJson(byte[] rawPayload) {
        try {
            return objectMapper.readTree(rawPayload);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid JSON webhook payload", ex);
        }
    }

    private String buildSanitizedMetadata(String eventType, String action, JsonNode root) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("event", eventType);
        if (action != null) {
            meta.put("action", action);
        }
        Long instId = longOrNull(root.path("installation"), "id");
        if (instId != null) {
            meta.put("github_installation_id", instId);
        }
        Long repoId = longOrNull(root.path("repository"), "id");
        if (repoId != null) {
            meta.put("github_repo_id", repoId);
        }
        String repoFullName = textOrNull(root.path("repository"), "full_name");
        if (repoFullName != null) {
            meta.put("repository_full_name", repoFullName);
        }
        JsonNode pr = root.path("pull_request");
        Integer prNum = intOrNull(pr, "number");
        if (prNum != null) {
            meta.put("pr_number", prNum);
        }
        String baseSha = textOrNull(pr.path("base"), "sha");
        String headSha = textOrNull(pr.path("head"), "sha");
        if (baseSha != null) {
            meta.put("base_sha", baseSha);
        }
        if (headSha != null) {
            meta.put("head_sha", headSha);
        }
        return objectMapper.writeValueAsString(meta);
    }

    private static String sha256Hex(byte[] rawPayload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawPayload);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode child = node.path(field);
        return child.isString() ? child.asString() : null;
    }

    private static Long longOrNull(JsonNode node, String field) {
        JsonNode child = node.path(field);
        return child.isIntegralNumber() ? child.asLong() : null;
    }

    private static Integer intOrNull(JsonNode node, String field) {
        JsonNode child = node.path(field);
        return child.isIntegralNumber() ? child.asInt() : null;
    }

    private static Instant parseInstantOrNull(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso);
        } catch (Exception ex) {
            return null;
        }
    }
}
