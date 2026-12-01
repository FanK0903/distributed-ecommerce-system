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
public class DeliveryAddress {
    @NotBlank @Size(max = 255)
    private String addressLine;

    @NotBlank @Size(max = 255)
    private String city;

    @NotBlank @Size(max = 255)
    private String postalCode;

    @NotBlank @Pattern(regexp = "[A-Z]{2}")
    private String countryCode;

}
