package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.AlertDeliveryLog;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertDeliveryLogRepository extends JpaRepository<AlertDeliveryLog, UUID> {
    List<AlertDeliveryLog> findTop100BySiteIdOrderBySentAtDesc(UUID siteId);
    List<AlertDeliveryLog> findBySiteIdAndChannelIdOrderBySentAtDesc(UUID siteId, UUID channelId);
}
