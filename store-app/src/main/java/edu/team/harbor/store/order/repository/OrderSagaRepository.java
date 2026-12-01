package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.order.model.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import java.util.UUID;
import java.util.Optional;
import java.util.List;
import java.util.Collection;
import java.time.Instant;

public interface OrderSagaRepository extends JpaRepository<OrderSaga, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from OrderSaga s where s.order.id = :id")
    Optional<OrderSaga> findByOrderIdForUpdate(@Param("id") UUID id);

    Optional<OrderSaga> findByOrderId(UUID orderId);
    @Query("select s.order.id from OrderSaga s where s.step not in (edu.team.harbor.store.order.model.SagaStep.DONE, edu.team.harbor.store.order.model.SagaStep.COMPENSATING, edu.team.harbor.store.order.model.SagaStep.MANUAL_REVIEW) and s.order.cancelRequested = false and s.order.status in (edu.team.harbor.store.order.model.OrderStatus.PROCESSING, edu.team.harbor.store.order.model.OrderStatus.ACTIVE) and s.nextAttemptAt <= :now and (s.leaseUntil is null or s.leaseUntil <= :now) order by s.nextAttemptAt, s.id")
    List<UUID> normalDue(@Param("now") Instant now, Pageable page);
    @Query("select s.order.id from OrderSaga s where s.step = edu.team.harbor.store.order.model.SagaStep.COMPENSATING and s.nextAttemptAt <= :now order by s.nextAttemptAt, s.id")
    List<UUID> compensationDue(@Param("now") Instant now, Pageable page);
    @Query("select s.order.id from OrderSaga s where s.step=edu.team.harbor.store.order.model.SagaStep.MANUAL_REVIEW and s.lastErrorCode='STOCK_QUERY_REQUIRES_REVIEW' and s.nextAttemptAt <= :now order by s.nextAttemptAt,s.id")
    List<UUID> stockReviewDue(@Param("now") Instant now, Pageable page);
    Page<OrderSaga> findByStepInAndNextAttemptAtLessThanEqualOrderByNextAttemptAtAsc(Collection<SagaStep> steps, Instant dueAt, Pageable pageable);
}
