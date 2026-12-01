package edu.team.harbor.store.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;

@Getter
@Setter
@Validated
@Component
@ConfigurationProperties(prefix = "harbor.integration")
public class IntegrationProperties {
    @NotNull
    private URI bankBaseUrl = URI.create("http://127.0.0.1:8081");
    @NotNull
    private URI deliveryBaseUrl = URI.create("http://127.0.0.1:8082");
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String serviceToken;
    @NotNull
    private Duration connectTimeout = Duration.ofSeconds(1);
    @NotNull
    private Duration readTimeout = Duration.ofSeconds(3);
    @Min(1)
    private int maxAttempts = 5;

    @jakarta.validation.constraints.AssertTrue(message = "integration URLs and timeouts must be valid")
    public boolean isValid() {
        return isHttpUrl(bankBaseUrl) && isHttpUrl(deliveryBaseUrl)
                && connectTimeout != null && !connectTimeout.isNegative() && !connectTimeout.isZero()
                && readTimeout != null && !readTimeout.isNegative() && !readTimeout.isZero();
    }

    private boolean isHttpUrl(URI uri) {
        return uri != null && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                && uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null && uri.getQuery() == null;
    }
}
