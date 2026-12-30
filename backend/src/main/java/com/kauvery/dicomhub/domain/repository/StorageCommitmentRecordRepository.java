package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.StorageCommitmentRecord;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StorageCommitmentRecordRepository extends JpaRepository<StorageCommitmentRecord, UUID> {
    List<StorageCommitmentRecord> findTop50BySiteIdOrderByCreatedAtDesc(UUID siteId);
}
