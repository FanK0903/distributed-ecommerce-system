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
@Table(name = "operation_attempt", uniqueConstraints = {@UniqueConstraint(columnNames = {"operation_id", "lease_token"})})
public class OperationAttempt extends AuditedEntity {
    @NotNull @Column(name = "operation_id", nullable = false)
    private UUID operationId;

    @NotNull @Column(name = "lease_token", nullable = false)
    private UUID leaseToken;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "state", nullable = false, length = 30)
    private OperationState state;

    @Column(name = "response_json", columnDefinition = "text")
    private String responseJson;

    @Column(name = "reason_code", length = 100)
    private String reasonCode;

    @Column(name = "applied", nullable = false)
    private boolean applied;
}
