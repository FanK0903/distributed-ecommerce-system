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
public class TransferCommand {
    @NotNull
    private UUID operationId;

    @NotNull
    private UUID orderRef;

    @NotBlank @Size(max = 255)
    private String fromAccount;

    @NotBlank @Size(max = 255)
    private String storeAccount;

    @NotNull @Valid
    private Money money;

    @JsonIgnore
    @AssertTrue(message = "transfer amount must be positive and accounts must differ")
    public boolean isTransferValid() {
        return money != null && money.getAmount() != null && money.getAmount().signum() > 0 && fromAccount != null && storeAccount != null && !fromAccount.equals(storeAccount);
    }

}
