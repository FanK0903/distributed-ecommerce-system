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
public class DeliveryRequest {
    @NotNull
    private UUID requestId;

    @NotNull
    private UUID orderId;

    @NotNull
    private UUID productId;

    @Positive
    private int quantity;

    @NotEmpty
    private List<@NotNull @Valid PickupAllocation> pickups;

    @NotNull @Valid
    private DeliveryAddress address;

    @NotBlank @Email @Size(max = 254)
    private String recipientEmail;

    @JsonIgnore
    @AssertTrue(message = "pickup allocations must match one product, distinct warehouses and the complete quantity")
    public boolean isAllocationComplete() {
        if (pickups == null || pickups.isEmpty() || productId == null || quantity <= 0) return false;
        java.util.Set<UUID> warehouses = new java.util.HashSet<>();
        long total = 0;
        for (PickupAllocation pickup : pickups) {
            if (pickup == null || pickup.getWarehouseId() == null || !productId.equals(pickup.getProductId()) || pickup.getQuantity() <= 0 || !warehouses.add(pickup.getWarehouseId())) return false;
            total += pickup.getQuantity();
        }
        return total == quantity;
    }

}
