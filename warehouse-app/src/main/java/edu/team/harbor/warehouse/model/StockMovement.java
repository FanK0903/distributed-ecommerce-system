package edu.team.harbor.warehouse.model;

import edu.team.harbor.contracts.OperationStatus;
import edu.team.harbor.contracts.ReservationState;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.util.UUID;

@Getter
@NoArgsConstructor
@Entity
@Table(name = "stock_movement", uniqueConstraints = {
        @UniqueConstraint(columnNames = "operation_id")
})
public class StockMovement extends AuditedEntity {
    @NotNull @Column(name = "operation_id", nullable = false, updatable = false)
    private UUID operationId;

    @NotNull @Column(name = "reservation_id", nullable = false, updatable = false)
    private UUID reservationId;

    @NotNull @Enumerated(EnumType.STRING) @Column(nullable = false, updatable = false, length = 20)
    private MovementType type;

    @Column(name = "on_hand_delta", nullable = false, updatable = false)
    private int onHandDelta;

    @Column(name = "reserved_delta", nullable = false, updatable = false)
    private int reservedDelta;

    @NotBlank @Column(name = "request_fingerprint", nullable = false, updatable = false, length = 64)
    private String requestFingerprint;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "result_state", nullable = false, updatable = false, length = 30)
    private ReservationState resultState;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "outcome_status", nullable = false, updatable = false, length = 30)
    private OperationStatus outcomeStatus;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 255)
    private String reasonCode;

    @Column(name = "simulated_restoration", nullable = false, updatable = false)
    private boolean simulatedRestoration;

    public StockMovement(UUID operationId, UUID reservationId, MovementType type,
            int onHandDelta, int reservedDelta, String fingerprint,
            ReservationState resultState, OperationStatus outcomeStatus,
            String reasonCode, boolean simulatedRestoration) {
        this.operationId = operationId;
        this.reservationId = reservationId;
        this.type = type;
        this.onHandDelta = onHandDelta;
        this.reservedDelta = reservedDelta;
        this.requestFingerprint = fingerprint;
        this.resultState = resultState;
        this.outcomeStatus = outcomeStatus;
        this.reasonCode = reasonCode;
        this.simulatedRestoration = simulatedRestoration;
    }
}
