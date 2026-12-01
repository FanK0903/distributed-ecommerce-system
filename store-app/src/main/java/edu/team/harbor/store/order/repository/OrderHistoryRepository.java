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

public interface OrderHistoryRepository extends JpaRepository<OrderHistory, UUID> {
    List<OrderHistory> findTop100ByOrderIdOrderByCreatedAtDesc(UUID orderId);
    List<OrderHistory> findByOrderIdOrderByCreatedAtAsc(UUID orderId);
}
