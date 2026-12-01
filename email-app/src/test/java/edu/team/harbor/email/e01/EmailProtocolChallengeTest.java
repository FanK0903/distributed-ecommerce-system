package edu.team.harbor.email.e01;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.PayloadCodec;
import edu.team.harbor.email.messaging.service.MessageRejectedException;
import edu.team.harbor.email.notification.service.*;
import jakarta.validation.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

@Tag("challenge")
class EmailProtocolChallengeTest {
    static ValidatorFactory factory;
    NotificationDecoder decoder;
    @BeforeAll static void open() { factory = Validation.buildDefaultValidatorFactory(); }
    @AfterAll static void close() { factory.close(); }
    @BeforeEach void prepare() { decoder = new NotificationDecoder(Fixtures.MAPPER, new PayloadCodec(Fixtures.MAPPER, factory.getValidator())); }

    @ParameterizedTest @ValueSource(strings = {"duplicate", "trailing", "wrong-version", "transport-id", "wrong-correlation", "wrong-order", "unknown-field"})
    void m11AndM12AmbiguousIdentityNeverReachesTheSender(String corruption) {
        var envelope = Fixtures.command(NotificationType.PICKED_UP); String body = new String(Fixtures.bytes(envelope), StandardCharsets.UTF_8);
        String transport = envelope.getMessageId().toString();
        switch (corruption) {
            case "duplicate" -> body = "{\"schemaVersion\":2," + body.substring(1);
            case "trailing" -> body += " {}";
            case "wrong-version" -> { envelope.setSchemaVersion(2); body = new String(Fixtures.bytes(envelope), StandardCharsets.UTF_8); }
            case "transport-id" -> transport = java.util.UUID.randomUUID().toString();
            case "wrong-correlation" -> { envelope.setCorrelationId(java.util.UUID.randomUUID().toString()); body = new String(Fixtures.bytes(envelope), StandardCharsets.UTF_8); }
            case "wrong-order" -> { envelope.getPayload().getTemplateData().put("orderId", java.util.UUID.randomUUID().toString()); body = new String(Fixtures.bytes(envelope), StandardCharsets.UTF_8); }
            case "unknown-field" -> body = "{\"untrusted\":true," + body.substring(1);
            default -> throw new AssertionError(corruption);
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8); String id = transport;
        assertThrows(MessageRejectedException.class, () -> decoder.decode(bytes, id));
    }

    @ParameterizedTest @ValueSource(strings = {"nested-duplicate", "[]", "true", "null", "{"})
    void ambiguousNestedTemplateOrSecondRootIsPermanentContractFailure(String corruption) {
        var envelope = Fixtures.command(NotificationType.PICKED_UP); String json = new String(Fixtures.bytes(envelope), StandardCharsets.UTF_8);
        String body = corruption.equals("nested-duplicate") ? json.replace("\"subject\":", "\"subject\":\"forged\",") : json + " " + corruption;
        var error = assertThrows(MessageRejectedException.class, () -> decoder.decode(body.getBytes(StandardCharsets.UTF_8), envelope.getMessageId().toString()));
        assertEquals("INVALID_MESSAGE_CONTRACT", error.getReasonCode()); assertTrue(error.isPermanent());
    }

    @Test void validUnicodeAndWhitespaceKeepTheSharedMapperAndFingerprintUnchanged() {
        var envelope = Fixtures.command(NotificationType.PICKED_UP); envelope.getPayload().getTemplateData().put("body", "订单已发货\nStatus: picked up");
        var codec = new PayloadCodec(Fixtures.MAPPER, factory.getValidator()); String before = codec.fingerprint(envelope);
        assertFalse(Fixtures.MAPPER.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        assertFalse(Fixtures.MAPPER.getFactory().isEnabled(JsonParser.Feature.STRICT_DUPLICATE_DETECTION));
        byte[] body = (new String(Fixtures.bytes(envelope), StandardCharsets.UTF_8) + " \r\n\t").getBytes(StandardCharsets.UTF_8);
        var decoded = decoder.decode(body, envelope.getMessageId().toString());
        assertEquals(envelope.getMessageId(), decoded.getMessageId()); assertEquals(envelope.getPayload().getTemplateData(), decoded.getPayload().getTemplateData());
        assertEquals(before, codec.fingerprint(decoded));
        assertFalse(Fixtures.MAPPER.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        assertFalse(Fixtures.MAPPER.getFactory().isEnabled(JsonParser.Feature.STRICT_DUPLICATE_DETECTION));
    }

    @ParameterizedTest @ValueSource(ints = {65535, 65536, 65537})
    void m16Utf8EnvelopeLimitsUseBytesRatherThanCharacterCount(int target) {
        var envelope = Fixtures.command(NotificationType.PICKED_UP);
        envelope.getPayload().getTemplateData().put("body", "中文");
        byte[] original = Fixtures.bytes(envelope); assertTrue(original.length < target);
        byte[] padded = java.util.Arrays.copyOf(original, target);
        java.util.Arrays.fill(padded, original.length, target, (byte) ' ');
        if (target <= 65536) assertEquals(envelope.getMessageId(), decoder.decode(padded, envelope.getMessageId().toString()).getMessageId());
        else assertThrows(MessageRejectedException.class, () -> decoder.decode(padded, envelope.getMessageId().toString()));
    }

    @ParameterizedTest @ValueSource(strings = {"\r\n", "\u2028", "\u2029", "\u0000", "\u202E"})
    void e10UntrustedLogContentCannotCreateAnotherLogRecord(String separator) {
        String cleaned = SimulatedEmailSender.safe("customer" + separator + "eventType=FORGED", 254);
        assertFalse(cleaned.contains(separator));
        assertTrue(cleaned.codePoints().noneMatch(point -> Character.isISOControl(point)
                || Character.getType(point) == Character.FORMAT || Character.getType(point) == Character.LINE_SEPARATOR
                || Character.getType(point) == Character.PARAGRAPH_SEPARATOR));
    }
}
