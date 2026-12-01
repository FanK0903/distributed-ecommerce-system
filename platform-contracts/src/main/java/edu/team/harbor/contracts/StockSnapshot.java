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
public class StockSnapshot {
    @NotNull
    private UUID warehouseId;

    @NotNull
    private UUID productId;

    @Min(0)
    private int onHand;

    @Min(0)
    private int reserved;

    @Min(0)
    private int available;

    @Min(0)
    private long version;

    @JsonIgnore
    @AssertTrue(message = "stock quantities must be consistent")
    public boolean isConsistent() {
        return reserved <= onHand && available == onHand - reserved;
    }

}
