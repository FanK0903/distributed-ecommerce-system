package edu.team.harbor.store.order.model;

import edu.team.harbor.store.model.AuditedEntity;
import edu.team.harbor.contracts.*;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "delivery_record", uniqueConstraints = {@UniqueConstraint(columnNames = {"order_id"}), @UniqueConstraint(columnNames = {"request_id"}), @UniqueConstraint(columnNames = {"ready_operation_id"})})
public class DeliveryRecord extends AuditedEntity {
    @NotNull @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @NotNull @Column(name = "request_id", updatable = false, nullable = false)
    private UUID requestId;

    @NotNull @Column(name = "ready_operation_id", updatable = false, nullable = false)
    private UUID readyOperationId;

    @Column(name = "delivery_ref", length = 255)
    private String deliveryRef;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "stage", nullable = false, length = 30)
    private DeliveryStage stage;

    @Column(name = "pickup_arranged", nullable = false)
    private boolean pickupArranged;

    @Column(name = "pickup_scheduled_at")
    private Instant pickupScheduledAt;

    @Column(name = "first_send_attempt_at")
    private Instant firstSendAttemptAt;

    @Column(name = "inventory_ready", nullable = false)
    private boolean inventoryReady;

    @Column(name = "last_sequence", nullable = false)
    private long lastSequence;
}
