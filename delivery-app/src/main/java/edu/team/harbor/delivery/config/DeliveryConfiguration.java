package edu.team.harbor.delivery.config;

import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.time.Clock;

@Configuration
public class DeliveryConfiguration {
    @Bean
    public Clock deliveryClock() { return Clock.systemUTC(); }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "harbor.delivery.scheduling-enabled", havingValue = "true", matchIfMissing = true)
    static class SchedulingConfiguration {
    }
}
