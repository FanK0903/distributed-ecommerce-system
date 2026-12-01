package edu.team.harbor.store.config;

import jakarta.validation.constraints.*;
import lombok.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

@Getter @Setter @Component @Validated
@ConfigurationProperties("harbor.recovery")
public class RecoveryProperties {
    @Min(1) @Max(100) private int maxRounds=12;
    @Min(1) @Max(86400) private int intervalSeconds=60;
    @Min(60) private int windowSeconds=86400;
}
