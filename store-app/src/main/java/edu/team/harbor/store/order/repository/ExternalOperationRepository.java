package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.notification.model.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;

public interface ExternalOperationRepository extends JpaRepository<ExternalOperation, UUID> {
    List<ExternalOperation> findByOrderId(UUID orderId);
    @Query("select o.operationId from ExternalOperation o where o.state = edu.team.harbor.store.order.model.OperationState.MANUAL_REVIEW and o.nextAttemptAt <= :now order by o.nextAttemptAt, o.id")
    List<UUID> reviewDue(@Param("now") Instant now, Pageable page);
    Optional<ExternalOperation> findByOperationId(UUID operationId);
    @Query("select o.order.id from ExternalOperation o where o.operationId = :id")
    UUID orderId(@Param("id") UUID id);
    Optional<ExternalOperation> findByOrderIdAndBusinessKey(UUID orderId, String key);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from ExternalOperation o where o.operationId = :id")
    Optional<ExternalOperation> lock(@Param("id") UUID id);
    @Query("select o.operationId from ExternalOperation o where (o.state in :states and o.nextAttemptAt <= :now) or (o.state = edu.team.harbor.store.order.model.OperationState.IN_FLIGHT and o.leaseUntil <= :now) order by o.nextAttemptAt, o.id")
    List<UUID> due(@Param("states") Collection<OperationState> states, @Param("now") Instant now, Pageable page);
}
