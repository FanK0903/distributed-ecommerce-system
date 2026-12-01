package edu.team.harbor.email.e01;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.*;
import edu.team.harbor.email.notification.service.NotificationDecoder;
import edu.team.harbor.email.messaging.service.MessageRejectedException;
import jakarta.validation.Validation;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class ContractTest {
    static jakarta.validation.ValidatorFactory factory;
    PayloadCodec codec;
    NotificationDecoder decoder;
    @BeforeAll static void validators() { factory = Validation.buildDefaultValidatorFactory(); }
    @AfterAll static void close() { factory.close(); }
    @BeforeEach void setup() { codec = new PayloadCodec(Fixtures.MAPPER, factory.getValidator()); decoder = new NotificationDecoder(Fixtures.MAPPER, codec); }
    @ParameterizedTest @EnumSource(NotificationType.class) void acceptsEveryExistingNotificationType(NotificationType type) {
        var e = Fixtures.command(type); assertEquals(type, decoder.decode(Fixtures.bytes(e), e.getMessageId().toString()).getPayload().getType());
    }
    @Test void canonicalFingerprintIgnoresMapOrdering() {
        var e = Fixtures.command(NotificationType.PICKED_UP); String before = codec.fingerprint(e);
        var map = new LinkedHashMap<String,String>(); e.getPayload().getTemplateData().entrySet().stream().sorted(Map.Entry.<String,String>comparingByKey().reversed()).forEach(x -> map.put(x.getKey(), x.getValue()));
        e.getPayload().setTemplateData(map); assertEquals(before, codec.fingerprint(e));
    }
    @Test void rejectsWrongProducerTypeVersionAndTransportId() {
        var e = Fixtures.command(NotificationType.PICKED_UP); e.setProducer("other"); rejects(e);
        e.setProducer("harbor-store"); e.setType(MessageTypes.NOTIFICATION_RESULT); rejects(e);
        e.setType(MessageTypes.NOTIFICATION_SEND); e.setSchemaVersion(2); rejects(e);
        e.setSchemaVersion(1); assertThrows(MessageRejectedException.class, () -> decoder.decode(Fixtures.bytes(e), UUID.randomUUID().toString()));
    }
    @Test void rejectsMissingInvalidEmailAndTemplateData() {
        var e = Fixtures.command(NotificationType.PICKED_UP); e.getPayload().setRecipient("not-email"); rejects(e);
        e.getPayload().setRecipient("customer@example.test"); e.getPayload().getTemplateData().remove("body"); rejects(e);
        e.getPayload().getTemplateData().put("body", "ok"); e.getPayload().getTemplateData().put("orderId", UUID.randomUUID().toString()); rejects(e);
    }
    @Test void rejectsWrongOrderCorrelationMissingPayloadAndBlankKey() {
        var e = Fixtures.command(NotificationType.PICKED_UP); e.setCorrelationId(UUID.randomUUID().toString()); rejects(e);
        e.setCorrelationId(e.getPayload().getOrderId().toString()); e.getPayload().setBusinessKey(" "); rejects(e);
        e.setPayload(null); rejects(e);
    }
    @Test void rejectsMalformedOversizedDuplicateAndUnknownJson() {
        assertThrows(MessageRejectedException.class, () -> decoder.decode("{".getBytes(), null));
        assertThrows(MessageRejectedException.class, () -> decoder.decode(new byte[65537], null));
        var e = Fixtures.command(NotificationType.PICKED_UP); String s = new String(Fixtures.bytes(e), StandardCharsets.UTF_8);
        assertThrows(MessageRejectedException.class, () -> decoder.decode(("{\"schemaVersion\":1," + s.substring(1)).getBytes(StandardCharsets.UTF_8), null));
        assertThrows(MessageRejectedException.class, () -> decoder.decode(("{\"unexpected\":true," + s.substring(1)).getBytes(StandardCharsets.UTF_8), null));
    }
    private void rejects(Object e) { assertThrows(MessageRejectedException.class, () -> decoder.decode(Fixtures.bytes(e), null)); }
}
