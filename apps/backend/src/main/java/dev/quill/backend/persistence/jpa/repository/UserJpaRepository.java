package dev.quill.backend.persistence.jpa.repository;

import dev.quill.backend.persistence.jpa.entity.UserEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserJpaRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByGithubUserId(Long githubUserId);
}
