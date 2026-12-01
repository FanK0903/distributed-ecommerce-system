package edu.team.harbor.contracts;

import jakarta.validation.constraints.*;
import lombok.*;
import java.util.UUID;

/** Durable result of the named control, including a fence against delayed requests. */
@Getter @Setter @NoArgsConstructor @AllArgsConstructor
public class DeliveryControlProof {
    @NotNull private UUID operationId;
    @NotBlank @Pattern(regexp = "INVENTORY_READY|ABORT_IF_UNACCEPTED|SYSTEM_STOP") private String action;
    private boolean requestFenced;
    private boolean systemStopped;
    private boolean pickedUp;
    private boolean inventoryReady;
}
