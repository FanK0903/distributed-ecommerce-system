package edu.team.harbor.delivery.dto;

import edu.team.harbor.contracts.DeliveryStage;
import jakarta.validation.constraints.*;
import java.util.Map;
import java.util.UUID;

public record PolicyUpdate(@NotNull UUID operationId, @PositiveOrZero long expectedRevision,
        @NotBlank @Size(max = 100) String actor, @NotBlank @Size(max = 255) String reason,
        @Min(1) @Max(3600000) long stageDelayMs,
        @DecimalMin("0.0") @DecimalMax("1.0") double lossProbability,
        @NotNull Map<DeliveryStage, @NotNull @DecimalMin("0.0") @DecimalMax("1.0") Double> stageProbabilities,
        DeliveryStage forcedLossAfter) {
}
