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
@Table(name = "message_failure", uniqueConstraints = {@UniqueConstraint(columnNames = {"consumer_name", "source_fingerprint"})})
public class MessageFailure extends AuditedEntity {
    @NotNull @Column(name = "consumer_name", nullable = false, length = 100)
    private String consumerName;

    @NotNull @Column(name = "source_fingerprint", nullable = false, length = 64)
    private String sourceFingerprint;

    @NotNull @Column(name = "message_id", nullable = false)
    private UUID messageId;

    @NotNull @Column(name = "body_base64", nullable = false, columnDefinition = "text")
    private String bodyBase64;

    @NotNull @Column(name = "correlation_id", nullable = false, length = 64)
    private String correlationId;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "replay_generation", nullable = false)
    private int replayGeneration;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "state", nullable = false, length = 30)
    private FailureState state;

    @NotNull @Column(name = "last_error_code", nullable = false, length = 100)
    private String lastErrorCode;
}
