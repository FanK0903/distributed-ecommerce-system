package edu.team.harbor.delivery.repository;

import edu.team.harbor.delivery.model.DeliveryPlan;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import java.time.Instant;
import java.util.*;

public interface DeliveryPlanRepository extends JpaRepository<DeliveryPlan, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from DeliveryPlan p where p.requestId = :id")
    Optional<DeliveryPlan> lockById(UUID id);

    @Query("select p.requestId from DeliveryPlan p where p.nextStageAt <= :now and p.fenced = false order by p.nextStageAt")
    List<UUID> findDue(Instant now, Pageable page);
}
