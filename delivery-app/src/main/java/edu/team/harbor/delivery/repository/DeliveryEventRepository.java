package edu.team.harbor.delivery.repository;

import edu.team.harbor.delivery.model.DeliveryEvent;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import java.time.Instant;
import java.util.*;

public interface DeliveryEventRepository extends JpaRepository<DeliveryEvent, UUID> {
    List<DeliveryEvent> findByRequestIdAndSequenceGreaterThanOrderBySequenceAsc(UUID requestId, long sequence);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from DeliveryEvent e where e.eventId = :id")
    Optional<DeliveryEvent> lockById(UUID id);

    @Query("select e.eventId from DeliveryEvent e where (e.publicationState = 'PENDING' and e.nextAttemptAt <= :now) or (e.publicationState = 'SENDING' and e.leaseUntil <= :now) order by e.occurredAt")
    List<UUID> findPublishable(Instant now, Pageable page);
}
