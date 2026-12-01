package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.order.model.PaymentRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface PaymentRecordRepository extends JpaRepository<PaymentRecord, UUID> {
    Optional<PaymentRecord> findByOrderId(UUID orderId);
}
