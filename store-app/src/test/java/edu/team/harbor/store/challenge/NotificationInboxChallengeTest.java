package edu.team.harbor.store.challenge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import edu.team.harbor.store.messaging.repository.*;
import edu.team.harbor.store.messaging.service.*;
import edu.team.harbor.store.notification.model.NotificationRecord;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import edu.team.harbor.store.order.model.StoreOrder;
import edu.team.harbor.store.order.model.ExternalOperation;
import edu.team.harbor.store.order.model.OperationType;
import edu.team.harbor.store.order.repository.*;
import jakarta.validation.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Consumer decisions only; persistence atomicity/ACK still require the existing real-broker suites. */
@Tag("challenge")
class NotificationInboxChallengeTest {
    static ValidatorFactory factory;
    final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    NotificationRecordRepository notifications;
    InboxMessageRepository inbox;
    MessageFailureRepository failures;
    StoreOrderRepository orders;
    ExternalOperationRepository operations;
    DeliveryEventRecordRepository events;
    DeliveryRecordRepository deliveries;
    InboxTransactionService consumer;
    NotificationRecord notification;
    UUID orderId;
    @BeforeAll static void open() { factory = Validation.buildDefaultValidatorFactory(); }
    @AfterAll static void close() { factory.close(); }
    @BeforeEach void prepare() {
        notifications = mock(NotificationRecordRepository.class); inbox = mock(InboxMessageRepository.class); failures = mock(MessageFailureRepository.class);
        orders = mock(StoreOrderRepository.class); var order = mock(StoreOrder.class); orderId = UUID.randomUUID(); when(order.getId()).thenReturn(orderId);
        operations = mock(ExternalOperationRepository.class); events = mock(DeliveryEventRecordRepository.class); deliveries = mock(DeliveryRecordRepository.class);
        notification = new NotificationRecord(); notification.setNotificationId(UUID.randomUUID()); notification.setBusinessKey(orderId + ":PICKED_UP");
        notification.setStatus(NotificationStatus.PENDING); notification.setOrder(order);
        when(notifications.findByNotificationId(notification.getNotificationId())).thenReturn(Optional.of(notification));
        when(orders.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(inbox.findByConsumerNameAndMessageId(anyString(), any())).thenReturn(Optional.empty());
        when(failures.findByConsumerNameAndSourceFingerprint(anyString(), anyString())).thenReturn(Optional.empty());
        consumer = new InboxTransactionService(mapper, new PayloadCodec(mapper, factory.getValidator()), inbox, orders,
                operations, events, notifications, failures, deliveries);
    }
    MessageEnvelope<NotificationResult> result(NotificationStatus status) {
        return new MessageEnvelope<>(UUID.randomUUID(), MessageTypes.NOTIFICATION_RESULT, 1, "harbor-email", orderId.toString(), null, Instant.now(),
                new NotificationResult(notification.getNotificationId(), notification.getBusinessKey(), status,
                        status == NotificationStatus.SENT ? Instant.parse("2026-10-22T00:00:00Z") : null, status == NotificationStatus.SENT ? null : "SEND_FAILED"));
    }
    void consume(MessageEnvelope<NotificationResult> envelope) throws Exception {
        consumer.process(MessagingConfig.RESULT_QUEUE, mapper.writeValueAsBytes(envelope), envelope.getMessageId().toString());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void m09SentIsMonotoneAcrossLateFailureAndRecovery(boolean failureFirst) throws Exception {
        var sent = result(NotificationStatus.SENT); var failure = result(NotificationStatus.DEAD_LETTER);
        consume(failureFirst ? failure : sent); consume(failureFirst ? sent : failure);
        assertEquals(NotificationStatus.SENT, notification.getStatus()); assertEquals(sent.getPayload().getSentAt(), notification.getSentAt());
        assertNull(notification.getLastErrorCode()); verify(inbox, times(2)).saveAndFlush(any());
    }

    @ParameterizedTest @ValueSource(strings = {"key", "producer", "type", "schema", "transport", "sent-proof"})
    void m12RejectedIdentityHasNoNotificationEffect(String corruption) throws Exception {
        var envelope = result(NotificationStatus.SENT); String transport = envelope.getMessageId().toString();
        switch (corruption) {
            case "key" -> envelope.getPayload().setBusinessKey("another-order:key");
            case "producer" -> envelope.setProducer("harbor-store");
            case "type" -> envelope.setType(MessageTypes.NOTIFICATION_SEND);
            case "schema" -> envelope.setSchemaVersion(2);
            case "transport" -> transport = UUID.randomUUID().toString();
            case "sent-proof" -> envelope.getPayload().setSentAt(null);
            default -> throw new AssertionError(corruption);
        }
        String id = transport; byte[] bytes = mapper.writeValueAsBytes(envelope);
        assertThrows(MessageRejectedException.class, () -> consumer.process(MessagingConfig.RESULT_QUEUE, bytes, id));
        assertEquals(NotificationStatus.PENDING, notification.getStatus()); verify(inbox, never()).saveAndFlush(any());
    }

    @ParameterizedTest @ValueSource(strings = {"duplicate", "trailing"})
    void m11AmbiguousResultCannotBeAcceptedAsSent(String corruption) throws Exception {
        var envelope = result(NotificationStatus.SENT); String json = mapper.writeValueAsString(envelope);
        String body = corruption.equals("duplicate") ? "{\"schemaVersion\":2," + json.substring(1) : json + " {}";
        var error = assertThrows(MessageRejectedException.class, () -> consumer.process(MessagingConfig.RESULT_QUEUE, body.getBytes(StandardCharsets.UTF_8), envelope.getMessageId().toString()));
        assertEquals("INVALID_MESSAGE_CONTRACT", error.getReasonCode()); assertTrue(error.isPermanent());
        assertEquals(NotificationStatus.PENDING, notification.getStatus()); verify(inbox, never()).saveAndFlush(any());
        verifyNoInteractions(notifications, inbox, failures, orders, operations, events, deliveries);
    }

    @ParameterizedTest @ValueSource(strings = {"nested-duplicate", "[]", "true", "null", "{"})
    void malformedPayloadIsRejectedBeforeBusinessAccess(String corruption) throws Exception {
        var envelope = result(NotificationStatus.SENT); String json = mapper.writeValueAsString(envelope);
        String body = corruption.equals("nested-duplicate") ? json.replace("\"status\":", "\"status\":\"DEAD_LETTER\",") : json + " " + corruption;
        var error = assertThrows(MessageRejectedException.class, () -> consumer.process(MessagingConfig.RESULT_QUEUE,
                body.getBytes(StandardCharsets.UTF_8), envelope.getMessageId().toString()));
        assertEquals("INVALID_MESSAGE_CONTRACT", error.getReasonCode()); assertTrue(error.isPermanent());
        assertEquals(NotificationStatus.PENDING, notification.getStatus()); assertNull(notification.getSentAt());
        assertNull(notification.getLastErrorCode());
        verifyNoInteractions(notifications, inbox, failures, orders, operations, events, deliveries);
    }

    @Test void validWhitespaceStillAppliesSentWithoutChangingSharedMapperOrFingerprint() throws Exception {
        var envelope = result(NotificationStatus.SENT); var codec = new PayloadCodec(mapper, factory.getValidator());
        String before = codec.fingerprint(envelope);
        assertFalse(mapper.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        assertFalse(mapper.getFactory().isEnabled(JsonParser.Feature.STRICT_DUPLICATE_DETECTION));
        consumer.process(MessagingConfig.RESULT_QUEUE, (mapper.writeValueAsString(envelope) + " \r\n\t").getBytes(StandardCharsets.UTF_8), envelope.getMessageId().toString());
        assertEquals(NotificationStatus.SENT, notification.getStatus()); assertEquals(envelope.getPayload().getSentAt(), notification.getSentAt());
        verify(inbox).saveAndFlush(argThat(row -> row.getMessageId().equals(envelope.getMessageId()) && row.getFingerprint().equals(before)));
        assertEquals(before, codec.fingerprint(envelope));
        assertFalse(mapper.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        assertFalse(mapper.getFactory().isEnabled(JsonParser.Feature.STRICT_DUPLICATE_DETECTION));
    }

    MessageEnvelope<DeliveryStageChanged> delivery() {
        var event = new DeliveryStageChanged(UUID.randomUUID(), UUID.randomUUID(), orderId, "delivery-ref", 2,
                DeliveryStage.PICKED_UP, Instant.now(), true, null);
        return new MessageEnvelope<>(UUID.randomUUID(), MessageTypes.DELIVERY_STAGE_CHANGED, 1, "harbor-delivery", orderId.toString(), null, Instant.now(), event);
    }

    @ParameterizedTest @ValueSource(strings = {"nested-duplicate", "trailing"})
    void deliveryUsesTheSameStrictEnvelopeBoundary(String corruption) throws Exception {
        var envelope = delivery(); String json = mapper.writeValueAsString(envelope);
        String body = corruption.equals("trailing") ? json + " {}" : json.replace("\"stage\":", "\"stage\":\"IN_TRANSIT\",");
        var error = assertThrows(MessageRejectedException.class, () -> consumer.process(MessagingConfig.DELIVERY_QUEUE,
                body.getBytes(StandardCharsets.UTF_8), envelope.getMessageId().toString()));
        assertEquals("INVALID_MESSAGE_CONTRACT", error.getReasonCode()); assertTrue(error.isPermanent());
        verifyNoInteractions(notifications, inbox, failures, orders, operations, events, deliveries);
    }

    @Test void validDeliveryWithWhitespaceStillStagesItsOriginalEvent() throws Exception {
        var envelope = delivery(); var event = envelope.getPayload(); var intent = mock(ExternalOperation.class);
        when(intent.getType()).thenReturn(OperationType.DELIVERY_REQUEST); when(intent.getOrder()).thenReturn(notification.getOrder());
        when(operations.findByOperationId(event.getRequestId())).thenReturn(Optional.of(intent));
        consumer.process(MessagingConfig.DELIVERY_QUEUE, (mapper.writeValueAsString(envelope) + "\r\n\t").getBytes(StandardCharsets.UTF_8), envelope.getMessageId().toString());
        verify(events).save(argThat(row -> row.getEventId().equals(event.getEventId()) && row.getSequence() == event.getSequence()
                && row.getRequestId().equals(event.getRequestId()) && row.getDeliveryRef().equals(event.getDeliveryRef())));
        verify(inbox).saveAndFlush(argThat(row -> row.getMessageId().equals(envelope.getMessageId())));
        verifyNoInteractions(notifications);
    }

    @Test void m16OversizedResultIsRejectedBeforeRepositoryAccess() {
        assertThrows(MessageRejectedException.class, () -> consumer.process(MessagingConfig.RESULT_QUEUE, new byte[65537], null));
        verifyNoInteractions(notifications, inbox, failures);
    }
}
