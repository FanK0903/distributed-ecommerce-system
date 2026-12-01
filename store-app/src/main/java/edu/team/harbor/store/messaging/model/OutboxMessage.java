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
@Table(name = "outbox_message", uniqueConstraints = {@UniqueConstraint(columnNames = {"business_key"})}, indexes = {@Index(name = "idx_outbox_due", columnList = "state,next_attempt_at")})
public class OutboxMessage extends AuditedEntity {
    @NotNull @Column(name = "message_id", updatable = false, nullable = false)
    private UUID messageId;

    @NotNull @Column(name = "business_key", updatable = false, nullable = false, length = 255)
    private String businessKey;

    @NotNull @Column(name = "exchange_name", updatable = false, nullable = false, length = 255)
    private String exchangeName;

    @NotNull @Column(name = "routing_key", updatable = false, nullable = false, length = 255)
    private String routingKey;

    @NotNull @Column(name = "body_base64", updatable = false, nullable = false, columnDefinition = "text")
    private String bodyBase64;

    @NotNull @Column(name = "correlation_id", updatable = false, nullable = false, length = 64)
    private String correlationId;

    @Column(name = "retry_attempt", updatable = false, nullable = false)
    private int retryAttempt;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "state", nullable = false, length = 30)
    private OutboxState state;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @NotNull @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "lease_token")
    private UUID leaseToken;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "last_error_code", length = 100)
    private String lastErrorCode;
}
