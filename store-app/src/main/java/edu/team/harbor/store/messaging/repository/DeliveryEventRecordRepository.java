package edu.team.harbor.store.messaging.repository;

import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.notification.model.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;

public interface DeliveryEventRecordRepository extends JpaRepository<DeliveryEventRecord, UUID> {
    Optional<DeliveryEventRecord> findByEventId(UUID id);
    Optional<DeliveryEventRecord> findByDeliveryRefAndSequence(String ref, long sequence);
    List<DeliveryEventRecord> findByOrderIdOrderBySequenceAsc(UUID orderId);
}
