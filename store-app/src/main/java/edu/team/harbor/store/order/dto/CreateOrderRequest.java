package edu.team.harbor.store.order.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import edu.team.harbor.store.order.dto.json.StrictOrderQuantityDeserializer;
import jakarta.validation.constraints.*;
import lombok.*;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
public class CreateOrderRequest {
    @NotNull private UUID productId;
    @JsonDeserialize(using = StrictOrderQuantityDeserializer.class)
    @NotNull @Positive private Integer quantity;
    @NotBlank @Email @Size(max = 254) private String recipientEmail;
    @NotBlank @Size(max = 1000) private String deliveryAddress;
    @Size(max = 255) private String city;
    @Size(max = 255) private String postalCode;
    @Pattern(regexp = "[A-Z]{2}") private String countryCode;
    public CreateOrderRequest(UUID productId, Integer quantity, String recipientEmail, String deliveryAddress) {
        this.productId = productId; this.quantity = quantity; this.recipientEmail = recipientEmail; this.deliveryAddress = deliveryAddress;
    }
    @com.fasterxml.jackson.annotation.JsonIgnore
    @AssertTrue(message = "delivery address requires complete city, postal code and country when structured fields are supplied")
    public boolean isStructuredAddressComplete() {
        return (city == null && postalCode == null && countryCode == null) ||
                (city != null && !city.isBlank() && postalCode != null && !postalCode.isBlank() && countryCode != null && countryCode.matches("[A-Z]{2}") && deliveryAddress != null && deliveryAddress.length() <= 255);
    }
}
