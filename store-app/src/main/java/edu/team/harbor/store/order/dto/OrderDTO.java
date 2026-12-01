package edu.team.harbor.store.order.dto;

import edu.team.harbor.store.order.model.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderDTO(UUID id, UUID productId, String productName, int quantity, BigDecimal unitPrice,
        BigDecimal totalAmount, String currency, String recipientEmail, String deliveryAddress,
        OrderStatus status, Instant createdAt, String processingMessage, OrderProgressDTO progress) {
    public OrderDTO(StoreOrder order) {
        this(order.getId(), order.getProduct().getId(), order.getProductNameSnapshot(), order.getQuantity(),
                order.getUnitPriceSnapshot(), order.getTotalAmount(), order.getCurrency(), order.getRecipientEmail(),
                order.getDeliveryAddressSnapshot(), order.getStatus(), order.getCreatedAt(),
                message(order.getStatus()), null);
    }
    public OrderDTO withProgress(OrderProgressDTO progress) {
        return new OrderDTO(id, productId, productName, quantity, unitPrice, totalAmount, currency, recipientEmail, deliveryAddress, status, createdAt, processingMessage, progress);
    }
    private static String message(OrderStatus status) {
        return switch (status) {
            case ACTIVE -> "Inventory confirmed and pickup released. Awaiting delivery.";
            case COMPLETED -> "Delivered. Notification results are tracked separately.";
            case CANCELLING -> "Processing stopped. Cancellation and any required stock or refund actions are pending.";
            case CANCELLED -> "Order cancelled. Check any outstanding refund or stock actions.";
            default -> "Order accepted. Stock, payment and delivery remain pending until confirmed.";
        };
    }
}
