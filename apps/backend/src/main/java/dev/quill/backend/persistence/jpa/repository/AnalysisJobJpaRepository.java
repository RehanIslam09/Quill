package dev.quill.backend.persistence.jpa.repository;

import dev.quill.backend.persistence.jpa.entity.AnalysisJobEntity;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AnalysisJobJpaRepository extends JpaRepository<AnalysisJobEntity, UUID> {
}
