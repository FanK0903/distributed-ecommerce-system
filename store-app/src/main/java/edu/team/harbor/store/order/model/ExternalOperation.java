package edu.team.harbor.store.order.model;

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
@Table(name = "external_operation", uniqueConstraints = {@UniqueConstraint(columnNames = {"operation_id"}), @UniqueConstraint(columnNames = {"order_id", "business_key"})}, indexes = {@Index(name = "idx_operation_due", columnList = "state,next_attempt_at")})
public class ExternalOperation extends AuditedEntity {
    @NotNull @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @NotNull @Column(name = "operation_id", updatable = false, nullable = false)
    private UUID operationId;

    @NotNull @Column(name = "business_key", updatable = false, nullable = false, length = 255)
    private String businessKey;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "type", updatable = false, nullable = false, length = 30)
    private OperationType type;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "expected_step", updatable = false, nullable = false, length = 30)
    private SagaStep expectedStep;

    @Column(name = "target_id", updatable = false)
    private UUID targetId;

    @Column(name = "resource_id", updatable = false)
    private UUID resourceId;

    @NotNull @Column(name = "request_json", updatable = false, nullable = false, columnDefinition = "text")
    private String requestJson;

    @NotNull @Column(name = "request_fingerprint", updatable = false, nullable = false, length = 64)
    private String requestFingerprint;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "state", nullable = false, length = 30)
    private OperationState state;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @NotNull @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "lease_token")
    private UUID leaseToken;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "last_error_code", length = 100)
    private String lastErrorCode;

    @Column(name = "response_json", columnDefinition = "text")
    private String responseJson;
}
