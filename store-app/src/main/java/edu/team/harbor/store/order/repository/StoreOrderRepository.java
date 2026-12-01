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

public interface StoreOrderRepository extends JpaRepository<StoreOrder, UUID> {
    Optional<StoreOrder> findByIdAndCustomerId(UUID id, UUID userId);
    Optional<StoreOrder> findByCustomerIdAndIdempotencyKey(UUID userId, String idempotencyKey);
    Page<StoreOrder> findByCustomerIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from StoreOrder o where o.id = :id")
    Optional<StoreOrder> findByIdForUpdate(@Param("id") UUID id);
}
