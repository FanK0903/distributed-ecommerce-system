package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.order.model.DeliveryRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface DeliveryRecordRepository extends JpaRepository<DeliveryRecord, UUID> {
    Optional<DeliveryRecord> findByOrderId(UUID orderId);
}
