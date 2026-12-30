package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.ValidationDatasetItem;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ValidationDatasetItemRepository extends JpaRepository<ValidationDatasetItem, UUID> {
    List<ValidationDatasetItem> findBySiteIdAndDatasetIdOrderByCreatedAtAsc(UUID siteId, UUID datasetId);
    Optional<ValidationDatasetItem> findByDatasetIdAndStudyId(UUID datasetId, UUID studyId);
    long countBySiteIdAndDatasetId(UUID siteId, UUID datasetId);
    void deleteBySiteIdAndDatasetId(UUID siteId, UUID datasetId);
}
