package edu.team.harbor.delivery.messaging;

import edu.team.harbor.contracts.MessageTypes;
import org.slf4j.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

// Reuses the Store/Email adaptation of tutorial-7 TradeDataProducer, with mandatory confirms.
@Component
@ConditionalOnProperty(name = "harbor.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class ConfirmedPublisher {
    private static final Logger log = LoggerFactory.getLogger(ConfirmedPublisher.class);
    private final RabbitTemplate template;
    private final String exchange;

    public ConfirmedPublisher(RabbitTemplate template, @Value("${harbor.delivery.events-exchange:harbor.events.v1}") String exchange) {
        this.template = template;
        this.exchange = exchange;
    }

    public boolean publish(OutboxTransactions.Claim claim) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Confirm inside DB transaction.");
        var properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(claim.eventId().toString());
        properties.setCorrelationId(claim.correlationId());
        var correlation = new CorrelationData(claim.eventId() + ":" + claim.leaseToken());
        try {
            template.send(exchange, MessageTypes.DELIVERY_STAGE_CHANGED,
                    new Message(claim.envelopeJson().getBytes(StandardCharsets.UTF_8), properties), correlation);
            var confirmation = correlation.getFuture().get(3, TimeUnit.SECONDS);
            return confirmation.isAck() && correlation.getReturned() == null;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception exception) {
            log.warn("eventType=DELIVERY_PUBLISH_UNCONFIRMED messageId={} correlationId={} cause={}",
                    claim.eventId(), claim.correlationId(), exception.getClass().getSimpleName());
            return false;
        }
    }
}
