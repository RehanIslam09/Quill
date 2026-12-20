package dev.quill.backend.persistence.jpa.repository;

import dev.quill.backend.persistence.jpa.entity.PullRequestRevisionEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PullRequestRevisionJpaRepository extends JpaRepository<PullRequestRevisionEntity, UUID> {

    Optional<PullRequestRevisionEntity> findByPullRequestIdAndBaseShaAndHeadSha(
            UUID pullRequestId, String baseSha, String headSha);
}
