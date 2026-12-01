package edu.team.harbor.warehouse.repository;

import edu.team.harbor.warehouse.model.StockMovement;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface StockMovementRepository extends JpaRepository<StockMovement, UUID> {
    Optional<StockMovement> findByOperationId(UUID operationId);
}
