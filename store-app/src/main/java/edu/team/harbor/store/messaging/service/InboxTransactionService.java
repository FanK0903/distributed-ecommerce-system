package edu.team.harbor.store.messaging.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.messaging.repository.*;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import edu.team.harbor.store.order.model.OperationType;
import edu.team.harbor.store.order.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

// Adapted from tutorial-7 TradeDataService: DTO-to-entity persistence inside one transaction.
@Service
public class InboxTransactionService {
    private final DeliveryRecordRepository deliveries;
    private final MessageFailureRepository failures;
    private final ObjectMapper mapper;
    private final PayloadCodec codec;
    private final InboxMessageRepository inbox;
    private final StoreOrderRepository orders;
    private final ExternalOperationRepository operations;
    private final DeliveryEventRecordRepository events;
    private final NotificationRecordRepository notifications;
    public InboxTransactionService(ObjectMapper mapper, PayloadCodec codec, InboxMessageRepository inbox, StoreOrderRepository orders,
            ExternalOperationRepository operations, DeliveryEventRecordRepository events, NotificationRecordRepository notifications, MessageFailureRepository failures, DeliveryRecordRepository deliveries) {
        this.deliveries = deliveries; this.failures = failures; this.mapper = mapper; this.codec = codec; this.inbox = inbox; this.orders = orders; this.operations = operations; this.events = events; this.notifications = notifications;
    }
    @Transactional
    public void process(String consumer, byte[] body, String transportMessageId) {
        if (body.length > 65536) throw rejected("MESSAGE_TOO_LARGE", true);
        Class<?> payloadType = consumer.equals(MessagingConfig.DELIVERY_QUEUE) ? DeliveryStageChanged.class : NotificationResult.class;
        MessageEnvelope<?> envelope;
        try {
            envelope = mapper.readerFor(mapper.getTypeFactory().constructParametricType(MessageEnvelope.class, payloadType))
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readValue(body);
            codec.validate(envelope);
        } catch (Exception exception) { throw rejected("INVALID_MESSAGE_CONTRACT", true); }
        String producer = consumer.equals(MessagingConfig.DELIVERY_QUEUE) ? "harbor-delivery" : "harbor-email";
        if (!MessagingConfig.routingKey(consumer).equals(envelope.getType()) || !producer.equals(envelope.getProducer())
                || (transportMessageId != null && !envelope.getMessageId().toString().equals(transportMessageId))) throw rejected("MESSAGE_IDENTITY_MISMATCH", true);
        UUID orderId;
        if (envelope.getPayload() instanceof DeliveryStageChanged event) {
            if (!List.of(DeliveryStage.REQUEST_RECEIVED, DeliveryStage.PICKED_UP, DeliveryStage.IN_TRANSIT, DeliveryStage.DELIVERED, DeliveryStage.LOST).contains(event.getStage())) throw rejected("INVALID_DELIVERY_STAGE", true);
            orderId = event.getOrderId();
        }
        else orderId = notifications.findByNotificationId(((NotificationResult) envelope.getPayload()).getNotificationId())
                .orElseThrow(() -> rejected("NOTIFICATION_NOT_FOUND", false)).getOrder().getId();
        var order = orders.findByIdForUpdate(orderId).orElseThrow(() -> rejected("ORDER_NOT_FOUND", false));
        String fingerprint = codec.fingerprint(envelope);
        var previous = inbox.findByConsumerNameAndMessageId(consumer, envelope.getMessageId());
        if (previous.isPresent()) {
            if (!previous.get().getFingerprint().equals(fingerprint)) throw rejected("MESSAGE_ID_CONFLICT", true);
            recovered(consumer, body); return;
        }
        if (envelope.getPayload() instanceof DeliveryStageChanged event) {
            var intent = operations.findByOperationId(event.getRequestId()).orElseThrow(() -> rejected("DELIVERY_INTENT_NOT_FOUND", false));
            if (intent.getType() != OperationType.DELIVERY_REQUEST || !intent.getOrder().getId().equals(orderId)) throw rejected("DELIVERY_ORDER_MISMATCH", true);
            var delivery = deliveries.findByOrderId(orderId);
            if (delivery.isPresent() && delivery.get().getDeliveryRef() != null) {
                var known = delivery.get();
                if (!known.getDeliveryRef().equals(event.getDeliveryRef())) throw rejected("DELIVERY_REFERENCE_CONFLICT", true);
                if (known.getLastSequence() > 0 && (known.getStage() == DeliveryStage.DELIVERED || known.getStage() == DeliveryStage.LOST)
                        && event.getSequence() > known.getLastSequence()) throw rejected("DELIVERY_TERMINAL_CONFLICT", true);
            }
            String eventFingerprint = codec.fingerprint(event);
            var old = events.findByEventId(event.getEventId());
            var sameSequence = events.findByDeliveryRefAndSequence(event.getDeliveryRef(), event.getSequence());
            if (old.isPresent()) {
                if (!old.get().getFingerprint().equals(eventFingerprint)) throw rejected("EVENT_ID_CONFLICT", true);
            } else {
                if (sameSequence.isPresent()) throw rejected("DELIVERY_SEQUENCE_CONFLICT", true);
                var row = new DeliveryEventRecord(); row.setOrder(order); row.setEventId(event.getEventId()); row.setRequestId(event.getRequestId());
                row.setDeliveryRef(event.getDeliveryRef()); row.setSequence(event.getSequence()); row.setFingerprint(eventFingerprint); row.setPayloadJson(codec.json(event));
                events.save(row); // P04 applies staged events in sequence and derives actual business notifications.
            }
        } else {
            var result = (NotificationResult) envelope.getPayload();
            var row = notifications.findByNotificationId(result.getNotificationId()).orElseThrow();
            if (!row.getBusinessKey().equals(result.getBusinessKey())) throw rejected("NOTIFICATION_KEY_MISMATCH", true);
            if (row.getStatus() != NotificationStatus.SENT) {
                row.setStatus(result.getStatus()); row.setSentAt(result.getSentAt());
                row.setLastErrorCode(result.getReasonCode() == null ? null : "EMAIL_REPORTED_FAILURE");
            }
        }
        var record = new InboxMessage(); record.setConsumerName(consumer); record.setMessageId(envelope.getMessageId()); record.setFingerprint(fingerprint); record.setProcessedAt(Instant.now());
        inbox.saveAndFlush(record); recovered(consumer, body);
    }
    private void recovered(String consumer, byte[] body) {
        failures.findByConsumerNameAndSourceFingerprint(consumer, edu.team.harbor.store.config.PayloadFingerprint.sha256(body))
                .ifPresent(row -> { row.setState(FailureState.RECOVERED); row.setLastErrorCode("RECOVERED"); });
    }
    private MessageRejectedException rejected(String code, boolean permanent) { return new MessageRejectedException(code, permanent); }
}
