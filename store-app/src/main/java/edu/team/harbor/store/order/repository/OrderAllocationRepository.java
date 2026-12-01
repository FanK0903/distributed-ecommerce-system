package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.order.model.OrderAllocation;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface OrderAllocationRepository extends JpaRepository<OrderAllocation, UUID> {
    List<OrderAllocation> findByOrderIdOrderByWarehouseIdAsc(UUID orderId);
}
