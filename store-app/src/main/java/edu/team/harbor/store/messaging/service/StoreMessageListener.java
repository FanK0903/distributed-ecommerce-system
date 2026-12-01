package edu.team.harbor.store.messaging.service;

import com.rabbitmq.client.Channel;
import edu.team.harbor.store.config.CorrelationIdFilter;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import org.slf4j.*;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import java.io.IOException;

// Adapted from tutorial-7 TradeDataConsumer: one shared decoder, service transaction, then manual ACK.
@Component
@ConditionalOnProperty(name = "harbor.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class StoreMessageListener {
    private static final Logger log = LoggerFactory.getLogger(StoreMessageListener.class);
    private final InboxTransactionService inbox;
    private final FailureTransactionService failures;
    public StoreMessageListener(InboxTransactionService inbox, FailureTransactionService failures) { this.inbox = inbox; this.failures = failures; }
    @RabbitListener(queues = MessagingConfig.DELIVERY_QUEUE)
    public void delivery(Message message, Channel channel) throws IOException { consume(MessagingConfig.DELIVERY_QUEUE, message, channel); }
    @RabbitListener(queues = MessagingConfig.RESULT_QUEUE)
    public void result(Message message, Channel channel) throws IOException { consume(MessagingConfig.RESULT_QUEUE, message, channel); }
    private String safeLogId(String value) { try { return java.util.UUID.fromString(value).toString(); } catch (Exception ignored) { return "invalid"; } }
    public void consume(String consumer, Message message, Channel channel) throws IOException {
        var properties = message.getMessageProperties(); long tag = properties.getDeliveryTag();
        String previous = MDC.get(CorrelationIdFilter.ATTRIBUTE), correlation = properties.getCorrelationId();
        if (correlation != null && correlation.matches("[A-Za-z0-9._-]{1,64}")) MDC.put(CorrelationIdFilter.ATTRIBUTE, correlation);
        try {
            try { inbox.process(consumer, message.getBody(), properties.getMessageId()); }
            catch (RuntimeException exception) {
                String code = exception instanceof MessageRejectedException rejected ? rejected.getReasonCode() : "MESSAGE_DB_OR_HANDLER_FAILURE";
                boolean permanent = exception instanceof MessageRejectedException rejected && rejected.isPermanent();
                Object header = properties.getHeaders().get(ConfirmedPublisher.ATTEMPT_HEADER);
                int attempt = header instanceof Number ? Math.max(0, Math.min(100, ((Number) header).intValue())) : 0;
                try {
                    try { failures.record(consumer, message.getBody(), properties.getMessageId(), correlation, attempt, code, permanent); }
                    catch (DataIntegrityViolationException conflict) {
                        // Retry through a fresh transaction, never inside the failed rollback-only transaction.
                        failures.record(consumer, message.getBody(), properties.getMessageId(), correlation, attempt, code, permanent);
                    }
                    log.warn("eventType=MESSAGE_RETRY_OR_DEAD consumer={} messageId={} reason={}", consumer, safeLogId(properties.getMessageId()), code);
                } catch (RuntimeException unavailable) {
                    channel.basicReject(tag, true); // Quorum delivery limit bounds fallback when DB persistence is unavailable.
                    return;
                }
            }
            channel.basicAck(tag, false); // Both inbox success and persisted retry/DLQ intent have committed here.
        } finally { if (previous == null) MDC.remove(CorrelationIdFilter.ATTRIBUTE); else MDC.put(CorrelationIdFilter.ATTRIBUTE, previous); }
    }
}
