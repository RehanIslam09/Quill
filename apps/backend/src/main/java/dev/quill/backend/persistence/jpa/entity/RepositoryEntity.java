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
@Table(name = "repositories")
public class RepositoryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "installation_id", nullable = false)
    private UUID installationId;

    @Column(name = "github_repo_id", nullable = false, unique = true)
    private Long githubRepoId;

    @Column(name = "owner", nullable = false, length = 255)
    private String owner;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "full_name", nullable = false, unique = true, length = 512)
    private String fullName;

    @Column(name = "default_branch", nullable = false, length = 255)
    private String defaultBranch;

    @Column(name = "primary_language", length = 64)
    private String primaryLanguage;

    @Column(name = "is_private", nullable = false)
    private boolean isPrivate;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "marked_for_deletion_at")
    private Instant markedForDeletionAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected RepositoryEntity() {
    }

    public RepositoryEntity(
            UUID installationId,
            Long githubRepoId,
            String owner,
            String name,
            String fullName,
            String defaultBranch,
            String primaryLanguage,
            boolean isPrivate,
            String status) {
        this.installationId = installationId;
        this.githubRepoId = githubRepoId;
        this.owner = owner;
        this.name = name;
        this.fullName = fullName;
        this.defaultBranch = defaultBranch;
        this.primaryLanguage = primaryLanguage;
        this.isPrivate = isPrivate;
        this.status = status;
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

    public UUID getInstallationId() {
        return installationId;
    }

    public Long getGithubRepoId() {
        return githubRepoId;
    }

    public String getOwner() {
        return owner;
    }

    public String getName() {
        return name;
    }

    public String getFullName() {
        return fullName;
    }

    public String getDefaultBranch() {
        return defaultBranch;
    }

    public String getPrimaryLanguage() {
        return primaryLanguage;
    }

    public boolean isPrivate() {
        return isPrivate;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Instant getMarkedForDeletionAt() {
        return markedForDeletionAt;
    }

    public void setMarkedForDeletionAt(Instant markedForDeletionAt) {
        this.markedForDeletionAt = markedForDeletionAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
