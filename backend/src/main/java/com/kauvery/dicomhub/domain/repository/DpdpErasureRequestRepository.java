package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.DpdpErasureRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DpdpErasureRequestRepository extends JpaRepository<DpdpErasureRequest, UUID> {
    List<DpdpErasureRequest> findBySiteIdOrderByCreatedAtDesc(UUID siteId);
}
