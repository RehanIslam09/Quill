package dev.quill.backend.persistence.jpa.repository;

import dev.quill.backend.persistence.jpa.entity.RepositoryConnectionEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RepositoryConnectionJpaRepository extends JpaRepository<RepositoryConnectionEntity, UUID> {

    Optional<RepositoryConnectionEntity> findByUserIdAndRepositoryId(UUID userId, UUID repositoryId);

    long countByRepositoryId(UUID repositoryId);
}
