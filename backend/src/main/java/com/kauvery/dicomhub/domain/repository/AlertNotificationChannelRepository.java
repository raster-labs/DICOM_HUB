package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.AlertNotificationChannel;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertNotificationChannelRepository extends JpaRepository<AlertNotificationChannel, UUID> {
    List<AlertNotificationChannel> findBySiteIdOrderByCreatedAtDesc(UUID siteId);
    List<AlertNotificationChannel> findBySiteIdAndActiveTrue(UUID siteId);
}
