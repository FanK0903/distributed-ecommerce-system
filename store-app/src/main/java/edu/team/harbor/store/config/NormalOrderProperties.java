package edu.team.harbor.store.config;

import jakarta.validation.constraints.*;
import lombok.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

@Getter
@Setter
@Component
@Validated
@ConfigurationProperties("harbor.normal-orders")
public class NormalOrderProperties {
    private boolean enabled = true;
    @NotBlank @Size(max = 255) private String storeBankAccount = "store-account";
}
