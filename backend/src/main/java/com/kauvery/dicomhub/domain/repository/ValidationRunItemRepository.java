package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.ValidationRunItem;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ValidationRunItemRepository extends JpaRepository<ValidationRunItem, UUID> {
    List<ValidationRunItem> findBySiteIdAndRunId(UUID siteId, UUID runId);
    void deleteBySiteIdAndRunId(UUID siteId, UUID runId);
}
