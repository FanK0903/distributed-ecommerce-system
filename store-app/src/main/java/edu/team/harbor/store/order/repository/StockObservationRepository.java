package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.order.model.StockObservation;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface StockObservationRepository extends JpaRepository<StockObservation, UUID> {
    List<StockObservation> findByOrderIdOrderByWarehouseIdAsc(UUID orderId);
}
