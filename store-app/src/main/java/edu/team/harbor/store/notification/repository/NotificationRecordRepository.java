package edu.team.harbor.store.notification.repository;

import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.notification.model.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;

public interface NotificationRecordRepository extends JpaRepository<NotificationRecord, UUID> {
    Optional<NotificationRecord> findByNotificationId(UUID id);
    Optional<NotificationRecord> findByBusinessKey(String key);
    List<NotificationRecord> findByOrderId(UUID orderId);
}
