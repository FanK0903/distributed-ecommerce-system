package edu.team.harbor.store.config.seed;

import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class WarehouseSeedData {
    @NotNull
    private UUID warehouseId;
    @NotBlank @Size(max = 100)
    private String code;
    @NotBlank @Size(max = 500) @Pattern(regexp = "https?://[^ ]+")
    private String baseUrl;
}
