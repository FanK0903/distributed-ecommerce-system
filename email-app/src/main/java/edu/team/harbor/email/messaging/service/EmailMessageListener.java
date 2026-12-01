package edu.team.harbor.email.messaging.service;

import com.rabbitmq.client.Channel;
import edu.team.harbor.email.notification.service.NotificationAcceptanceService;
import edu.team.harbor.email.config.MessagingConfig;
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
public class EmailMessageListener {
    private static final Logger log = LoggerFactory.getLogger(EmailMessageListener.class);
    private final NotificationAcceptanceService inbox;
    private final FailureTransactionService failures;
    public EmailMessageListener(NotificationAcceptanceService inbox, FailureTransactionService failures) { this.inbox = inbox; this.failures = failures; }
    @RabbitListener(queues = "${harbor.email.queue:harbor.email.send.v1}")
    public void notification(Message message, Channel channel) throws IOException {
        consume(message.getMessageProperties().getConsumerQueue(), message, channel);
    }
    private String safeLogId(String value) { try { return java.util.UUID.fromString(value).toString(); } catch (Exception ignored) { return "invalid"; } }
    public void consume(String consumer, Message message, Channel channel) throws IOException {
        var properties = message.getMessageProperties(); long tag = properties.getDeliveryTag();
        String previous = MDC.get("correlationId"), correlation = properties.getCorrelationId();
        if (correlation != null && correlation.matches("[A-Za-z0-9._-]{1,64}")) MDC.put("correlationId", correlation);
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
                    try { Thread.sleep(1000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    channel.basicReject(tag, true); // Quorum delivery limit bounds fallback when DB persistence is unavailable.
                    return;
                }
            }
            if (message.getBody().length > 65536) { channel.basicReject(tag, false); return; }
            channel.basicAck(tag, false); // Both inbox success and persisted retry/DLQ intent have committed here.
            log.info("eventType=EMAIL_COMMAND_SETTLED messageId={}", safeLogId(properties.getMessageId()));
        } finally { if (previous == null) MDC.remove("correlationId"); else MDC.put("correlationId", previous); }
    }
}
