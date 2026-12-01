package edu.team.harbor.email.e01;
import edu.team.harbor.contracts.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.util.*;
class Fixtures {
    static final ObjectMapper MAPPER = JsonMapper.builder().addModule(new JavaTimeModule()).build();
    static MessageEnvelope<NotificationCommand> command(NotificationType type) {
        UUID order = UUID.randomUUID();
        var payload = new NotificationCommand(UUID.randomUUID(), order, order + ":" + type, "customer@example.test", type,
                new LinkedHashMap<>(Map.of("subject", "Harbor order", "body", "Status " + type, "orderId", order.toString())));
        return new MessageEnvelope<>(UUID.randomUUID(), MessageTypes.NOTIFICATION_SEND, 1, "harbor-store", order.toString(), null, Instant.now(), payload);
    }
    static byte[] bytes(Object value) {
        try { return MAPPER.writeValueAsBytes(value); } catch (Exception e) { throw new IllegalArgumentException(e); }
    }
}
