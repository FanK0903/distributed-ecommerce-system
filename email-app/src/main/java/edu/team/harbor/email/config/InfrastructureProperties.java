package edu.team.harbor.email.config;

import jakarta.validation.constraints.*;
import lombok.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;
import java.time.Duration;

@Getter
@Setter
@Validated
@Component
@ConfigurationProperties("harbor.infrastructure")
public class InfrastructureProperties {
    @Min(1) @Max(50) private int batchSize = 5;
    @Min(1) @Max(20) private int maxAttempts = 5;
    @NotNull private Duration leaseDuration = Duration.ofSeconds(30);
    @NotNull private Duration confirmTimeout = Duration.ofSeconds(5);
    @Min(1) @Max(20) private int consumerAttempts = 3;
    @Min(100) @Max(60000) private int retryDelayMs = 1000;
    @AssertTrue(message = "infrastructure durations must be positive; lease must exceed confirm timeout")
    public boolean isValid() {
        return leaseDuration != null && confirmTimeout != null && !confirmTimeout.isNegative()
                && !confirmTimeout.isZero() && leaseDuration.compareTo(confirmTimeout.plusSeconds(1)) > 0;
    }
    public Duration backoff(int attempt) { return Duration.ofSeconds(1L << Math.min(Math.max(0, attempt - 1), 6)); }
}
