package edu.team.harbor.store.messaging.repository;

import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.notification.model.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;

public interface MessageFailureRepository extends JpaRepository<MessageFailure, UUID> {
    @Query("select f.correlationId from MessageFailure f where f.id = :id")
    Optional<String> correlationId(@Param("id") UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<MessageFailure> findByConsumerNameAndSourceFingerprint(String consumer, String fingerprint);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from MessageFailure f where f.id = :id")
    Optional<MessageFailure> lock(@Param("id") UUID id);
}
