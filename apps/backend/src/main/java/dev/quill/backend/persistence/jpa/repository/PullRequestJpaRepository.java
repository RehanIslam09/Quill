package dev.quill.backend.persistence.jpa.repository;

import dev.quill.backend.persistence.jpa.entity.PullRequestEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PullRequestJpaRepository extends JpaRepository<PullRequestEntity, UUID> {

    Optional<PullRequestEntity> findByRepositoryIdAndGithubPrNumber(UUID repositoryId, Integer githubPrNumber);
}
