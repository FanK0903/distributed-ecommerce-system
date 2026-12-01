package edu.team.harbor.delivery.repository;

import edu.team.harbor.delivery.model.PolicyChange;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface PolicyChangeRepository extends JpaRepository<PolicyChange, UUID> {
}
