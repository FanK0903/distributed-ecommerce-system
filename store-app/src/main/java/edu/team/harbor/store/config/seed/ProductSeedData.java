package edu.team.harbor.store.config.seed;

import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ProductSeedData {
    @NotBlank @Size(max = 100)
    private String sku;
    @NotBlank @Size(max = 255)
    private String name;
    @NotNull @DecimalMin("0.00") @Digits(integer = 12, fraction = 2)
    private BigDecimal unitPrice;
    @NotBlank @Pattern(regexp = "[A-Z]{3}")
    private String currency;
}
