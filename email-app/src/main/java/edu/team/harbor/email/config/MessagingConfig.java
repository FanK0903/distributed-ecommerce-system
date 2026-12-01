package edu.team.harbor.email.config;

import edu.team.harbor.contracts.MessageTypes;
import org.springframework.amqp.core.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.stereotype.Component;
import lombok.Getter;

// Adapted from tutorial-7 MessagingConfig and the Store's durable topology.
@Getter
@Component
public class MessagingConfig {
    private final String queue;
    private final String eventsExchange;
    private final String retryExchange;
    private final String deadExchange;
    public MessagingConfig(@Value("${harbor.email.queue:harbor.email.send.v1}") String queue,
            @Value("${harbor.email.events-exchange:harbor.events.v1}") String eventsExchange,
            @Value("${harbor.email.retry-exchange:harbor.retry.v1}") String retryExchange,
            @Value("${harbor.email.dead-exchange:harbor.dead.v1}") String deadExchange) {
        this.queue = queue; this.eventsExchange = eventsExchange;
        this.retryExchange = retryExchange; this.deadExchange = deadExchange;
    }
    @Bean
    @ConditionalOnProperty(name = "harbor.messaging.enabled", havingValue = "true", matchIfMissing = true)
    public Declarables emailTopology(InfrastructureProperties policy) {
        return new Declarables(new TopicExchange(eventsExchange, true, false),
                new DirectExchange(retryExchange, true, false), new DirectExchange(deadExchange, true, false),
                QueueBuilder.durable(queue).quorum().deadLetterExchange(deadExchange).deadLetterRoutingKey(queue)
                    .withArgument("x-delivery-limit", policy.getConsumerAttempts())
                    .withArgument("x-dead-letter-strategy", "at-least-once").withArgument("x-overflow", "reject-publish").build(),
                QueueBuilder.durable(queue + ".retry").quorum().ttl(policy.getRetryDelayMs())
                    .deadLetterExchange(eventsExchange).deadLetterRoutingKey(MessageTypes.NOTIFICATION_SEND)
                    .withArgument("x-dead-letter-strategy", "at-least-once").withArgument("x-overflow", "reject-publish").build(),
                QueueBuilder.durable(queue + ".dlq").quorum().build(),
                new Binding(queue, Binding.DestinationType.QUEUE, eventsExchange, MessageTypes.NOTIFICATION_SEND, null),
                new Binding(queue + ".retry", Binding.DestinationType.QUEUE, retryExchange, queue, null),
                new Binding(queue + ".dlq", Binding.DestinationType.QUEUE, deadExchange, queue, null));
    }
}
