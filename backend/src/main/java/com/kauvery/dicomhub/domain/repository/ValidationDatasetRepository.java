package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.ValidationDataset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ValidationDatasetRepository extends JpaRepository<ValidationDataset, UUID> {
    List<ValidationDataset> findBySiteIdOrderByCreatedAtDesc(UUID siteId);
    Optional<ValidationDataset> findByIdAndSiteId(UUID id, UUID siteId);
}
