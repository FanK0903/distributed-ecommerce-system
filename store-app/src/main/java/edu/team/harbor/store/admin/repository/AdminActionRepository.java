package edu.team.harbor.store.admin.repository;
import edu.team.harbor.store.admin.model.AdminAction;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface AdminActionRepository extends JpaRepository<AdminAction,UUID> {
    Optional<AdminAction> findByRequestId(UUID requestId);
}
