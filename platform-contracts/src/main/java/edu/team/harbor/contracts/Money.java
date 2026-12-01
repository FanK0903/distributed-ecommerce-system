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
public class Money {
    @NotNull @DecimalMin("0.00") @Digits(integer = 18, fraction = 2)
    private BigDecimal amount;

    @NotBlank @Pattern(regexp = "[A-Z]{3}")
    private String currency;

}
