package edu.team.harbor.email.messaging.repository;

import edu.team.harbor.email.messaging.model.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;

public interface InboxMessageRepository extends JpaRepository<InboxMessage, UUID> {
    Optional<InboxMessage> findByConsumerNameAndMessageId(String consumer, UUID messageId);
}
