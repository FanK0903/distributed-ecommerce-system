package edu.team.harbor.contracts;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.UUID;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class DeliveryReceipt {
    @NotNull
    private UUID requestId;

    @NotNull
    private OperationStatus status;

    @Size(max = 255)
    private String deliveryRef;


    private boolean pickupArranged;


    private Instant pickupScheduledAt;

    @NotNull
    private DeliveryStage stage;

    @Size(max = 255)
    private String reasonCode;

    @Valid
    private DeliveryControlProof control;

    public DeliveryReceipt(UUID requestId, OperationStatus status, String deliveryRef, boolean pickupArranged,
            Instant pickupScheduledAt, DeliveryStage stage, String reasonCode) {
        this(requestId, status, deliveryRef, pickupArranged, pickupScheduledAt, stage, reasonCode, null);
    }

    @JsonIgnore
    @AssertTrue(message = "arranged pickup requires a delivery reference and scheduled time")
    public boolean isPickupEvidenceComplete() {
        return !pickupArranged || (status == OperationStatus.SUCCEEDED && deliveryRef != null && !deliveryRef.isBlank() && pickupScheduledAt != null);
    }

}
