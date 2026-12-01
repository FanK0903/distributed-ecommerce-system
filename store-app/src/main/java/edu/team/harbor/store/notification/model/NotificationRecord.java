package edu.team.harbor.store.notification.model;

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
@Table(name = "notification_record", uniqueConstraints = {@UniqueConstraint(columnNames = {"notification_id"}), @UniqueConstraint(columnNames = {"business_key"})})
public class NotificationRecord extends AuditedEntity {
    @NotNull @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @NotNull @Column(name = "notification_id", updatable = false, nullable = false)
    private UUID notificationId;

    @NotNull @Column(name = "business_key", updatable = false, nullable = false, length = 255)
    private String businessKey;

    @NotNull @Column(name = "recipient", updatable = false, nullable = false, length = 254)
    private String recipient;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "type", updatable = false, nullable = false, length = 30)
    private NotificationType type;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "status", nullable = false, length = 30)
    private NotificationStatus status;

    @NotNull @Column(name = "command_fingerprint", updatable = false, nullable = false, length = 64)
    private String commandFingerprint;

    @NotNull @Column(name = "command_json", updatable = false, nullable = false, columnDefinition = "text")
    private String commandJson;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "last_error_code", length = 100)
    private String lastErrorCode;
}
