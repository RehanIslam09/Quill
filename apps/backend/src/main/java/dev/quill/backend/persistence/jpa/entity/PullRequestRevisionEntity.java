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
@Table(name = "pull_request_revisions")
public class PullRequestRevisionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "pull_request_id", nullable = false)
    private UUID pullRequestId;

    @Column(name = "repository_id", nullable = false)
    private UUID repositoryId;

    @Column(name = "revision_number", nullable = false)
    private Integer revisionNumber;

    @Column(name = "base_sha", nullable = false, length = 40)
    private String baseSha;

    @Column(name = "head_sha", nullable = false, length = 40)
    private String headSha;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PullRequestRevisionEntity() {
    }

    public PullRequestRevisionEntity(
            UUID pullRequestId,
            UUID repositoryId,
            Integer revisionNumber,
            String baseSha,
            String headSha) {
        this.pullRequestId = pullRequestId;
        this.repositoryId = repositoryId;
        this.revisionNumber = revisionNumber;
        this.baseSha = baseSha;
        this.headSha = headSha;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getPullRequestId() {
        return pullRequestId;
    }

    public UUID getRepositoryId() {
        return repositoryId;
    }

    public Integer getRevisionNumber() {
        return revisionNumber;
    }

    public String getBaseSha() {
        return baseSha;
    }

    public String getHeadSha() {
        return headSha;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
