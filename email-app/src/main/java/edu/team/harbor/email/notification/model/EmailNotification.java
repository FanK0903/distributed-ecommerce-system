package edu.team.harbor.email.notification.model;
import edu.team.harbor.email.model.AuditedEntity;
import edu.team.harbor.contracts.NotificationType;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;
@Getter @Setter @NoArgsConstructor
@Entity
@Table(name = "email_notification", indexes = @Index(name = "idx_email_due", columnList = "state,next_attempt_at"))
public class EmailNotification extends AuditedEntity {
    @Column(nullable = false, updatable = false, unique = true)
    private UUID notificationId;

    @Column(nullable = false, updatable = false, unique = true, length = 255)
    private String businessKey;

    @Column(nullable = false, updatable = false)
    private UUID orderId;

    @Column(nullable = false, updatable = false)
    private UUID commandMessageId;

    @Column(nullable = false, updatable = false, length = 254)
    private String recipient;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 40)
    private NotificationType type;

    @Column(nullable = false, updatable = false, columnDefinition = "text")
    private String commandJson;

    @Column(nullable = false, updatable = false, length = 64)
    private String commandFingerprint;

    @Column(nullable = false, updatable = false, columnDefinition = "text")
    private String subject;

    @Column(nullable = false, updatable = false, columnDefinition = "text")
    private String body;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private EmailState state;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private Instant nextAttemptAt;

    @Column()
    private UUID leaseToken;

    @Column()
    private Instant leaseUntil;

    @Column()
    private Instant sentAt;

    @Column(length = 100)
    private String lastErrorCode;
}
