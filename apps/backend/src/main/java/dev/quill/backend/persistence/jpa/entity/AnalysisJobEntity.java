package dev.quill.backend.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "analysis_jobs")
public class AnalysisJobEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "repository_id", nullable = false)
    private UUID repositoryId;

    @Column(name = "pull_request_revision_id")
    private UUID pullRequestRevisionId;

    @Column(name = "repository_version_id")
    private UUID repositoryVersionId;

    @Column(name = "webhook_delivery_id")
    private UUID webhookDeliveryId;

    @Column(name = "job_type", nullable = false, length = 32)
    private String jobType;

    @Column(name = "target_sha", nullable = false, length = 40)
    private String targetSha;

    @Column(name = "idempotency_key", nullable = false, length = 255)
    private String idempotencyKey;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "worker_id", length = 128)
    private String workerId;

    @Column(name = "heartbeat_at")
    private Instant heartbeatAt;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;

    @Column(name = "error_message")
    private String errorMessage;

    @Column(name = "enqueued_at")
    private Instant enqueuedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AnalysisJobEntity() {
    }

    public AnalysisJobEntity(
            UUID repositoryId,
            UUID pullRequestRevisionId,
            UUID repositoryVersionId,
            String jobType,
            String targetSha,
            String idempotencyKey,
            int maxAttempts) {
        this.repositoryId = repositoryId;
        this.pullRequestRevisionId = pullRequestRevisionId;
        this.repositoryVersionId = repositoryVersionId;
        this.jobType = jobType;
        this.targetSha = targetSha;
        this.idempotencyKey = idempotencyKey;
        this.status = "PENDING";
        this.attemptCount = 0;
        this.maxAttempts = maxAttempts;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        if (this.nextAttemptAt == null) {
            this.nextAttemptAt = now;
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getRepositoryId() {
        return repositoryId;
    }

    public UUID getPullRequestRevisionId() {
        return pullRequestRevisionId;
    }

    public UUID getRepositoryVersionId() {
        return repositoryVersionId;
    }

    public String getJobType() {
        return jobType;
    }

    public String getTargetSha() {
        return targetSha;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getStatus() {
        return status;
    }

    public String getWorkerId() {
        return workerId;
    }

    public Instant getHeartbeatAt() {
        return heartbeatAt;
    }

    public Instant getLeaseExpiresAt() {
        return leaseExpiresAt;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public Instant getEnqueuedAt() {
        return enqueuedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
