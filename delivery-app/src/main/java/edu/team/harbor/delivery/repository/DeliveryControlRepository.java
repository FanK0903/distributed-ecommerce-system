package edu.team.harbor.delivery.repository;

import edu.team.harbor.delivery.model.DeliveryControl;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface DeliveryControlRepository extends JpaRepository<DeliveryControl, UUID> {
}
