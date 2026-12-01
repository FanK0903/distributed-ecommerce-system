package edu.team.harbor.email.maintenance.repository;
import edu.team.harbor.email.maintenance.model.EmailMaintenanceAction;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface EmailMaintenanceActionRepository extends JpaRepository<EmailMaintenanceAction,UUID> {
    Optional<EmailMaintenanceAction> findByRequestId(UUID requestId);
}
