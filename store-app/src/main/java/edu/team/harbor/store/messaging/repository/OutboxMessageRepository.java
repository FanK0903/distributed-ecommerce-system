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

public interface OutboxMessageRepository extends JpaRepository<OutboxMessage, UUID> {
    @Query("select o.correlationId from OutboxMessage o where o.id = :id")
    Optional<String> correlationId(@Param("id") UUID id);
    @Query("select o.id from OutboxMessage o where o.state = edu.team.harbor.store.messaging.model.OutboxState.MANUAL_REVIEW and o.nextAttemptAt <= :now order by o.nextAttemptAt, o.id")
    List<UUID> reviewDue(@Param("now") Instant now, Pageable page);
    Optional<OutboxMessage> findByBusinessKey(String key);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OutboxMessage o where o.id = :id")
    Optional<OutboxMessage> lock(@Param("id") UUID id);
    @Query("select o.id from OutboxMessage o where (o.state = edu.team.harbor.store.messaging.model.OutboxState.READY and o.nextAttemptAt <= :now) or (o.state = edu.team.harbor.store.messaging.model.OutboxState.IN_FLIGHT and o.leaseUntil <= :now) order by o.nextAttemptAt, o.id")
    List<UUID> due(@Param("now") Instant now, Pageable page);
}
