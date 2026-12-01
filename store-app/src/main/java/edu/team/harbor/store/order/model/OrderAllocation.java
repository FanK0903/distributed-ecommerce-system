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
@Table(name = "order_allocation", uniqueConstraints = {@UniqueConstraint(columnNames = {"order_id", "allocation_attempt", "warehouse_id"}), @UniqueConstraint(columnNames = {"reserve_operation_id"}), @UniqueConstraint(columnNames = {"commit_operation_id"})})
public class OrderAllocation extends AuditedEntity {
    @NotNull @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @NotNull @Column(name = "warehouse_id", updatable = false, nullable = false)
    private UUID warehouseId;

    @Column(name = "allocation_attempt", updatable = false, nullable = false)
    private int allocationAttempt;

    @Column(name = "quantity", updatable = false, nullable = false)
    private int quantity;

    @NotNull @Column(name = "reserve_operation_id", updatable = false, nullable = false)
    private UUID reserveOperationId;

    @NotNull @Column(name = "commit_operation_id", updatable = false, nullable = false)
    private UUID commitOperationId;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "state", nullable = false, length = 30)
    private ReservationState state;

    @Column(name = "reservation_ref", length = 255)
    private String reservationRef;
}
