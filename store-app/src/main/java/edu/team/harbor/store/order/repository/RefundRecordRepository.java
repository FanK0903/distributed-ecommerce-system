package edu.team.harbor.store.order.repository;
import edu.team.harbor.store.order.model.RefundRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface RefundRecordRepository extends JpaRepository<RefundRecord, UUID> {
    Optional<RefundRecord> findByOrderId(UUID orderId);

}
