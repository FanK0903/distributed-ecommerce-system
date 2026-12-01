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
public class ReservationResult {
    @NotNull
    private UUID operationId;

    @NotNull
    private OperationStatus status;

    @NotNull
    private ReservationState state;

    @Size(max = 255)
    private String reservationRef;

    @Positive
    private Integer quantity;

    @Size(max = 255)
    private String reasonCode;

    @JsonIgnore
    @AssertTrue(message = "successful reservation must identify its quantity and reference")
    public boolean isSuccessfulResultComplete() {
        return status != OperationStatus.SUCCEEDED || (reservationRef != null && !reservationRef.isBlank() && quantity != null && quantity > 0 && state != ReservationState.UNKNOWN && state != ReservationState.INTENT);
    }

}
