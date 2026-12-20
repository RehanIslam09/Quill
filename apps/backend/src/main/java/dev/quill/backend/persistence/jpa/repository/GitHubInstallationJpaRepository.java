package dev.quill.backend.persistence.jpa.repository;

import dev.quill.backend.persistence.jpa.entity.GitHubInstallationEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GitHubInstallationJpaRepository extends JpaRepository<GitHubInstallationEntity, UUID> {

    Optional<GitHubInstallationEntity> findByGithubInstallationId(Long githubInstallationId);
}
