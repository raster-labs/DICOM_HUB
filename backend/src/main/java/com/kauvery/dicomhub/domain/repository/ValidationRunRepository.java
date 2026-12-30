package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.ValidationRun;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ValidationRunRepository extends JpaRepository<ValidationRun, UUID> {
    List<ValidationRun> findBySiteIdOrderByCreatedAtDesc(UUID siteId);
    List<ValidationRun> findBySiteIdAndDatasetIdOrderByCreatedAtDesc(UUID siteId, UUID datasetId);
    Optional<ValidationRun> findByIdAndSiteId(UUID id, UUID siteId);
}
