package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.notification.model.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;

public interface OperationAttemptRepository extends JpaRepository<OperationAttempt, UUID> {
    List<OperationAttempt> findTop50ByOperationIdOrderByCreatedAtDesc(UUID operationId);
    boolean existsByOperationIdAndLeaseToken(UUID operationId, UUID token);
    List<OperationAttempt> findByOperationIdOrderByCreatedAtAsc(UUID operationId);
}
