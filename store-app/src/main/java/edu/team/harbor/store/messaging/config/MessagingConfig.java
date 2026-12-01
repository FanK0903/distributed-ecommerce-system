package edu.team.harbor.store.messaging.config;

import edu.team.harbor.contracts.MessageTypes;
import edu.team.harbor.store.config.InfrastructureProperties;
import org.springframework.amqp.core.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import java.util.*;

// Adapted from tutorial-7 MessagingConfig; Store owns only its two consumers.
@Configuration
@ConditionalOnProperty(name = "harbor.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class MessagingConfig {
    public static final String DELIVERY_QUEUE = "harbor.store.delivery.v1";
    public static final String RESULT_QUEUE = "harbor.store.notification-result.v1";
    public static final String DEAD_EXCHANGE = "harbor.dead.v1";
    public static final String RETRY_EXCHANGE = "harbor.retry.v1";
    public static String routingKey(String consumer) {
        if (consumer.equals(DELIVERY_QUEUE)) return MessageTypes.DELIVERY_STAGE_CHANGED;
        if (consumer.equals(RESULT_QUEUE)) return MessageTypes.NOTIFICATION_RESULT;
        throw new IllegalArgumentException("Unknown Store consumer.");
    }
    @Bean
    public Declarables storeTopology(InfrastructureProperties policy) {
        List<Declarable> declarations = new ArrayList<>();
        declarations.add(new TopicExchange(MessageTypes.EVENTS_EXCHANGE, true, false));
        declarations.add(new DirectExchange(DEAD_EXCHANGE, true, false));
        declarations.add(new DirectExchange(RETRY_EXCHANGE, true, false));
        for (String name : List.of(DELIVERY_QUEUE, RESULT_QUEUE)) {
            var main = QueueBuilder.durable(name).quorum().deadLetterExchange(DEAD_EXCHANGE).deadLetterRoutingKey(name)
                    .withArgument("x-delivery-limit", policy.getConsumerAttempts())
                    .withArgument("x-dead-letter-strategy", "at-least-once").withArgument("x-overflow", "reject-publish").build();
            var retry = QueueBuilder.durable(name + ".retry").quorum().ttl(policy.getRetryDelayMs())
                    .deadLetterExchange(MessageTypes.EVENTS_EXCHANGE).deadLetterRoutingKey(routingKey(name))
                    .withArgument("x-dead-letter-strategy", "at-least-once").withArgument("x-overflow", "reject-publish").build();
            var dead = QueueBuilder.durable(name + ".dlq").quorum().build();
            declarations.addAll(List.of(main, retry, dead,
                    new Binding(name, Binding.DestinationType.QUEUE, MessageTypes.EVENTS_EXCHANGE, routingKey(name), null),
                    new Binding(name + ".retry", Binding.DestinationType.QUEUE, RETRY_EXCHANGE, name, null),
                    new Binding(name + ".dlq", Binding.DestinationType.QUEUE, DEAD_EXCHANGE, name, null)));
        }
        return new Declarables(declarations);
    }
}
