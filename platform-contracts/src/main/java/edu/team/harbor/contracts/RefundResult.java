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
public class RefundResult {
    @NotNull
    private UUID operationId;

    @NotNull
    private OperationStatus status;

    @Size(max = 255)
    private String refundTransactionRef;

    @Size(max = 255)
    private String originalTransactionRef;

    @Size(max = 255)
    private String reasonCode;

    @JsonIgnore
    @AssertTrue(message = "successful refund must identify both transactions")
    public boolean isSuccessfulResultComplete() {
        return status != OperationStatus.SUCCEEDED || (refundTransactionRef != null && !refundTransactionRef.isBlank() && originalTransactionRef != null && !originalTransactionRef.isBlank());
    }

}
