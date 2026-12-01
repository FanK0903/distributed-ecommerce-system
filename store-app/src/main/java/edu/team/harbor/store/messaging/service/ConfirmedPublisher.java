package edu.team.harbor.store.messaging.service;

import edu.team.harbor.store.config.InfrastructureProperties;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

// Adapted from tutorial-7 TradeDataProducer's RabbitTemplate send; persistent, correlated and mandatory.
@Component
@ConditionalOnProperty(name = "harbor.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class ConfirmedPublisher {
    public static final String ATTEMPT_HEADER = "x-harbor-attempt";
    private final RabbitTemplate template;
    private final InfrastructureProperties policy;
    public ConfirmedPublisher(RabbitTemplate template, InfrastructureProperties policy) { this.template = template; this.policy = policy; }
    public boolean publish(OutboxTransactionService.Claim claim) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Broker confirms must be outside DB transactions.");
        var properties = new MessageProperties(); properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT); properties.setMessageId(claim.messageId().toString());
        properties.setCorrelationId(claim.correlationId()); properties.setHeader(ATTEMPT_HEADER, claim.retryAttempt());
        var correlation = new CorrelationData(claim.id() + ":" + claim.leaseToken());
        try {
            template.send(claim.exchange(), claim.routingKey(), new Message(Base64.getDecoder().decode(claim.bodyBase64()), properties), correlation);
            var confirm = correlation.getFuture().get(policy.getConfirmTimeout().toMillis(), TimeUnit.MILLISECONDS);
            return confirm.isAck() && correlation.getReturned() == null;
        } catch (InterruptedException exception) { Thread.currentThread().interrupt(); return false; }
        catch (Exception exception) { return false; }
    }
}
