package dev.quill.backend.persistence.jpa.repository;

import dev.quill.backend.persistence.jpa.entity.RepositoryEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RepositoryJpaRepository extends JpaRepository<RepositoryEntity, UUID> {

    Optional<RepositoryEntity> findByGithubRepoId(Long githubRepoId);

    Optional<RepositoryEntity> findByFullName(String fullName);
}
