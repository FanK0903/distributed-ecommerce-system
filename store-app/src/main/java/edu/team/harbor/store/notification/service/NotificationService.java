package edu.team.harbor.store.notification.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.messaging.service.OutboxTransactionService;
import edu.team.harbor.store.notification.model.NotificationRecord;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import edu.team.harbor.store.order.repository.StoreOrderRepository;
import edu.team.harbor.store.order.service.port.NotificationPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Service
public class NotificationService implements NotificationPort {
    private final NotificationRecordRepository notifications;
    private final StoreOrderRepository orders;
    private final OutboxTransactionService outbox;
    private final PayloadCodec codec;
    public NotificationService(NotificationRecordRepository notifications, StoreOrderRepository orders, OutboxTransactionService outbox, PayloadCodec codec) {
        this.notifications = notifications; this.orders = orders; this.outbox = outbox; this.codec = codec;
    }
    @Override
    @Transactional
    public UUID enqueueNotification(NotificationCommand command) {
        codec.validate(command);
        var order = orders.findByIdForUpdate(command.getOrderId()).orElseThrow();
        if (!order.getRecipientEmail().equals(command.getRecipient())) throw new IllegalArgumentException("Notification recipient must match the order snapshot.");
        var previous = notifications.findByBusinessKey(command.getBusinessKey());
        String fingerprint = codec.fingerprint(command);
        if (previous.isPresent()) {
            if (!previous.get().getCommandFingerprint().equals(fingerprint)) throw new IllegalArgumentException("Notification business key conflicts.");
            return previous.get().getNotificationId();
        }
        var row = new NotificationRecord(); row.setOrder(order); row.setNotificationId(command.getNotificationId()); row.setBusinessKey(command.getBusinessKey());
        row.setRecipient(command.getRecipient()); row.setType(command.getType()); row.setStatus(NotificationStatus.PENDING);
        row.setCommandJson(codec.json(command)); row.setCommandFingerprint(fingerprint); notifications.saveAndFlush(row);
        var envelope = new MessageEnvelope<>(UUID.randomUUID(), MessageTypes.NOTIFICATION_SEND, 1, "harbor-store", order.getId().toString(), null, Instant.now(), command);
        outbox.enqueue("notification:" + command.getNotificationId(), envelope.getMessageId(), MessageTypes.EVENTS_EXCHANGE,
                MessageTypes.NOTIFICATION_SEND, codec.json(envelope).getBytes(StandardCharsets.UTF_8), order.getId().toString(), 0);
        return command.getNotificationId();
    }
    @Transactional
    public UUID stage(UUID orderId, String deliveryRef, NotificationType type) {
        if (deliveryRef == null || deliveryRef.isBlank() || deliveryRef.length() > 255 || !List.of(NotificationType.PICKED_UP, NotificationType.IN_TRANSIT, NotificationType.DELIVERED).contains(type)) throw new IllegalArgumentException("Invalid stage notification.");
        return template(orderId, orderId + ":" + edu.team.harbor.store.config.PayloadFingerprint.sha256(deliveryRef.getBytes(StandardCharsets.UTF_8)) + ":" + type, type, "Delivery stage: " + type + ".");
    }
    @Transactional
    public UUID cancellation(UUID orderId) { return template(orderId, orderId + ":cancellation", NotificationType.ORDER_CANCELLED, "Order cancelled. Any required refund and inventory compensation are tracked separately."); }
    @Transactional
    public UUID refund(UUID orderId, UUID refundOperation, NotificationType type) {
        if (refundOperation == null || !List.of(NotificationType.REFUND_PENDING, NotificationType.REFUND_SUCCEEDED, NotificationType.REFUND_REVIEW, NotificationType.REFUND_NOT_REQUIRED).contains(type)) throw new IllegalArgumentException("Invalid refund notification.");
        return template(orderId, orderId + ":" + refundOperation + ":" + type, type, "Refund status: " + type + ".");
    }
    private UUID template(UUID orderId, String key, NotificationType type, String text) {
        var order = orders.findByIdForUpdate(orderId).orElseThrow();
        var id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        return enqueueNotification(new NotificationCommand(id, orderId, key, order.getRecipientEmail(), type,
                Map.of("subject", "Harbor Store order " + orderId, "body", text, "orderId", orderId.toString())));
    }
}
