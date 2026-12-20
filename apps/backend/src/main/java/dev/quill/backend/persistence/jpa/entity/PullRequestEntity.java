package dev.quill.backend.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "pull_requests")
public class PullRequestEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "repository_id", nullable = false)
    private UUID repositoryId;

    @Column(name = "github_pr_number", nullable = false)
    private Integer githubPrNumber;

    @Column(name = "title", nullable = false)
    private String title;

    @Column(name = "author", nullable = false, length = 255)
    private String author;

    @Column(name = "base_branch", nullable = false, length = 255)
    private String baseBranch;

    @Column(name = "head_branch", nullable = false, length = 255)
    private String headBranch;

    @Column(name = "latest_revision_id")
    private UUID latestRevisionId;

    @Column(name = "state", nullable = false, length = 32)
    private String state;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PullRequestEntity() {
    }

    public PullRequestEntity(
            UUID repositoryId,
            Integer githubPrNumber,
            String title,
            String author,
            String baseBranch,
            String headBranch,
            String state) {
        this.repositoryId = repositoryId;
        this.githubPrNumber = githubPrNumber;
        this.title = title;
        this.author = author;
        this.baseBranch = baseBranch;
        this.headBranch = headBranch;
        this.state = state;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getRepositoryId() {
        return repositoryId;
    }

    public Integer getGithubPrNumber() {
        return githubPrNumber;
    }

    public String getTitle() {
        return title;
    }

    public String getAuthor() {
        return author;
    }

    public String getBaseBranch() {
        return baseBranch;
    }

    public String getHeadBranch() {
        return headBranch;
    }

    public UUID getLatestRevisionId() {
        return latestRevisionId;
    }

    public void setLatestRevisionId(UUID latestRevisionId) {
        this.latestRevisionId = latestRevisionId;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
