package edu.team.harbor.delivery.config;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration
@ConditionalOnProperty(name = "harbor.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class MessagingConfig {
    @Bean
    public TopicExchange deliveryEventsExchange(@Value("${harbor.delivery.events-exchange:harbor.events.v1}") String name) {
        return new TopicExchange(name, true, false);
    }
}
