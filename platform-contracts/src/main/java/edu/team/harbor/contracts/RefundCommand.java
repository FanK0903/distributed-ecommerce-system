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
public class RefundCommand {
    @NotNull
    private UUID operationId;

    @NotNull
    private UUID orderRef;

    @NotBlank @Size(max = 255)
    private String originalTransactionRef;

    @NotNull @Valid
    private Money money;

    @NotBlank @Size(max = 255)
    private String reasonCode;

    @JsonIgnore
    @AssertTrue(message = "refund amount must be positive")
    public boolean isRefundPositive() {
        return money != null && money.getAmount() != null && money.getAmount().signum() > 0;
    }

}
