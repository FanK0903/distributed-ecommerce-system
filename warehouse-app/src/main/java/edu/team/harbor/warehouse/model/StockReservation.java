package edu.team.harbor.warehouse.model;

import edu.team.harbor.contracts.*;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.util.UUID;

@Getter
@NoArgsConstructor
@Entity
@Table(name = "stock_reservation", uniqueConstraints = {
        @UniqueConstraint(columnNames = "reserve_operation_id")
})
public class StockReservation extends AuditedEntity {
    @NotNull @Column(name = "reserve_operation_id", nullable = false, updatable = false)
    private UUID reserveOperationId;

    @NotNull @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @NotNull @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Positive @Column(nullable = false, updatable = false)
    private int quantity;

    @Positive @Column(name = "allocation_attempt", nullable = false, updatable = false)
    private int allocationAttempt;

    @NotBlank @Column(name = "request_fingerprint", nullable = false, updatable = false, length = 64)
    private String requestFingerprint;

    @NotNull @Enumerated(EnumType.STRING) @Column(nullable = false, length = 30)
    private OperationStatus outcomeStatus;

    @NotNull @Enumerated(EnumType.STRING) @Column(nullable = false, length = 30)
    private ReservationState state;

    @Column(name = "reservation_ref", length = 36, updatable = false)
    private String reservationRef;

    @Column(name = "reason_code", length = 100)
    private String reasonCode;

    public StockReservation(UUID operationId, UUID orderId, UUID productId, int quantity,
            int allocationAttempt, String fingerprint, OperationStatus status,
            ReservationState state, String reservationRef, String reasonCode) {
        this.reserveOperationId = operationId;
        this.orderId = orderId;
        this.productId = productId;
        this.quantity = quantity;
        this.allocationAttempt = allocationAttempt;
        this.requestFingerprint = fingerprint;
        this.outcomeStatus = status;
        this.state = state;
        this.reservationRef = reservationRef;
        this.reasonCode = reasonCode;
    }

    public void moveTo(ReservationState next) {
        state = next;
        outcomeStatus = OperationStatus.SUCCEEDED;
        reasonCode = null;
    }
}
