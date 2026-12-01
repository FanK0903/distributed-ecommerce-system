package edu.team.harbor.email.config;
import jakarta.validation.constraints.*;
import lombok.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;
import java.time.Duration;
@Getter @Setter @Component @Validated @ConfigurationProperties("harbor.email.send")
public class EmailSendProperties {
    @Min(1) @Max(20) private int maxAttempts = 5;
    @NotNull private Duration leaseDuration = Duration.ofSeconds(30);
    @AssertTrue(message = "Email send lease must be positive and at most five minutes")
    public boolean isValid() { return leaseDuration != null && leaseDuration.compareTo(Duration.ofSeconds(1)) >= 0 && leaseDuration.compareTo(Duration.ofMinutes(5)) <= 0; }
    public Duration backoff(int attempt) { return Duration.ofSeconds(1L << Math.min(Math.max(0, attempt - 1), 6)); }
}
