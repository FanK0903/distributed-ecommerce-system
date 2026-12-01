package edu.team.harbor.email.notification.repository;
import edu.team.harbor.email.notification.model.EmailNotification;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
import java.time.Instant;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
public interface EmailNotificationRepository extends JpaRepository<EmailNotification, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select n from EmailNotification n where n.id=:id")
    Optional<EmailNotification> lock(@Param("id") UUID id);
    @Query("select n.id from EmailNotification n where ((n.state=edu.team.harbor.email.notification.model.EmailState.READY or n.state=edu.team.harbor.email.notification.model.EmailState.RETRY_WAIT) and n.nextAttemptAt<=:now) or (n.state=edu.team.harbor.email.notification.model.EmailState.PROCESSING and n.leaseUntil<=:now) order by n.nextAttemptAt,n.id")
    List<UUID> due(@Param("now") Instant now, Pageable page);
    Optional<EmailNotification> findByNotificationId(UUID id);
    Optional<EmailNotification> findByBusinessKey(String key);
}
