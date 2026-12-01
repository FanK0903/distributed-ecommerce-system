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
public class DeliveryStageChanged {
    @NotNull
    private UUID eventId;

    @NotNull
    private UUID requestId;

    @NotNull
    private UUID orderId;

    @NotBlank @Size(max = 255)
    private String deliveryRef;

    @Positive
    private long sequence;

    @NotNull
    private DeliveryStage stage;

    @NotNull
    private Instant occurredAt;


    private boolean pickupArranged;

    @Size(max = 255)
    private String reasonCode;

}
