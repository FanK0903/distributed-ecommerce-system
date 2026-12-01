package edu.team.harbor.store.order.repository;
import edu.team.harbor.store.order.model.CancellationRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface CancellationRecordRepository extends JpaRepository<CancellationRecord, UUID> {
    Optional<CancellationRecord> findByOrderId(UUID orderId);

    @org.springframework.data.jpa.repository.Query("select c.order.id from CancellationRecord c where c.complete=false and c.nextAttemptAt <= :now order by c.nextAttemptAt, c.id")
    List<UUID> due(@org.springframework.data.repository.query.Param("now") java.time.Instant now, org.springframework.data.domain.Pageable page);

}
