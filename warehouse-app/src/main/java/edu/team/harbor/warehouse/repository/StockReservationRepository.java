package edu.team.harbor.warehouse.repository;

import edu.team.harbor.warehouse.model.StockReservation;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.*;

public interface StockReservationRepository extends JpaRepository<StockReservation, UUID> {
    Optional<StockReservation> findByReserveOperationId(UUID operationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from StockReservation r where r.reserveOperationId=:operationId")
    Optional<StockReservation> findByOperationIdForUpdate(@Param("operationId") UUID operationId);
}
