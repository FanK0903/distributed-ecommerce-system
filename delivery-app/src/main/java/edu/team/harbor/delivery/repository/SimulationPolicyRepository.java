package edu.team.harbor.delivery.repository;

import edu.team.harbor.delivery.model.SimulationPolicy;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import java.util.Optional;

public interface SimulationPolicyRepository extends JpaRepository<SimulationPolicy, Integer> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from SimulationPolicy p where p.id = 1")
    Optional<SimulationPolicy> lockPolicy();
}
