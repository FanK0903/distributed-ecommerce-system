package edu.team.harbor.email.notification.service;
import com.fasterxml.jackson.databind.*;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.PayloadCodec;
import edu.team.harbor.email.messaging.service.MessageRejectedException;
import org.springframework.stereotype.Component;
import java.io.IOException;

@Component
public class NotificationDecoder {
    public static final int MAX_BYTES = 65536;
    private final ObjectMapper mapper;
    private final PayloadCodec codec;
    public NotificationDecoder(ObjectMapper mapper, PayloadCodec codec) { this.mapper = mapper; this.codec = codec; }
    public MessageEnvelope<NotificationCommand> decode(byte[] body, String messageId) {
        if (body == null || body.length > MAX_BYTES) throw rejected("MESSAGE_TOO_LARGE");
        MessageEnvelope<NotificationCommand> envelope;
        try {
            envelope = mapper.readerFor(mapper.getTypeFactory().constructParametricType(MessageEnvelope.class, NotificationCommand.class))
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readValue(body);
            codec.validate(envelope);
        } catch (IOException | IllegalArgumentException | jakarta.validation.ValidationException exception) {
            throw rejected("INVALID_MESSAGE_CONTRACT");
        }
        if (!MessageTypes.NOTIFICATION_SEND.equals(envelope.getType()) || !"harbor-store".equals(envelope.getProducer())
                || (messageId != null && !envelope.getMessageId().toString().equals(messageId))) throw rejected("MESSAGE_IDENTITY_MISMATCH");
        var command = envelope.getPayload();
        if (!command.getOrderId().toString().equals(envelope.getCorrelationId())) throw rejected("ORDER_CORRELATION_MISMATCH");
        var data = command.getTemplateData();
        if (data.get("subject") == null || data.get("subject").isBlank() || data.get("body") == null || data.get("body").isBlank()
                || (data.containsKey("orderId") && !command.getOrderId().toString().equals(data.get("orderId")))) throw rejected("INVALID_TEMPLATE");
        return envelope;
    }
    private MessageRejectedException rejected(String code) { return new MessageRejectedException(code, true); }
}
