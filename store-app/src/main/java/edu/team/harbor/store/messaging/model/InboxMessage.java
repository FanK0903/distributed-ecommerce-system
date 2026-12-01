package edu.team.harbor.store.messaging.model;

import edu.team.harbor.store.model.AuditedEntity;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.contracts.NotificationStatus;
import edu.team.harbor.contracts.NotificationType;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "inbox_message", uniqueConstraints = {@UniqueConstraint(columnNames = {"consumer_name", "message_id"})})
public class InboxMessage extends AuditedEntity {
    @NotNull @Column(name = "consumer_name", nullable = false, length = 100)
    private String consumerName;

    @NotNull @Column(name = "message_id", nullable = false)
    private UUID messageId;

    @NotNull @Column(name = "fingerprint", nullable = false, length = 64)
    private String fingerprint;

    @NotNull @Column(name = "processed_at", nullable = false)
    private Instant processedAt;
}
