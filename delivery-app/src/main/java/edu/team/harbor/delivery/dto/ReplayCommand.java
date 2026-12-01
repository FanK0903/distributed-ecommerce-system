package edu.team.harbor.delivery.dto;

import jakarta.validation.constraints.*;
import java.util.UUID;

public record ReplayCommand(@NotNull UUID operationId, @NotBlank @Size(max = 100) String actor,
        @NotBlank @Size(max = 255) String reason) {
}
