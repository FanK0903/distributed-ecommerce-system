package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.order.model.OrderDeliveryAddress;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface OrderDeliveryAddressRepository extends JpaRepository<OrderDeliveryAddress, UUID> {
    Optional<OrderDeliveryAddress> findByOrderId(UUID orderId);
}
