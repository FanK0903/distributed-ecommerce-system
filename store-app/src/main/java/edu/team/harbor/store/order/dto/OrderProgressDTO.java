package edu.team.harbor.store.order.dto;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.order.model.SagaStep;
import java.util.*;
import java.time.Instant;

public record OrderProgressDTO(SagaStep step, String attentionCode, OperationStatus paymentStatus, DeliveryStage deliveryStage,
        boolean inventoryReady, List<Allocation> allocations, List<Event> events, List<Notification> notifications, Cancellation cancellation, Refund refund, boolean cancellationAvailable, ShippingAddress shippingAddress) {
    public record ShippingAddress(String addressLine,String city,String postalCode,String countryCode) { }
    public record Cancellation(String source, edu.team.harbor.store.order.model.CancellationState state, boolean compensationComplete, String attentionCode) { }
    public record Refund(edu.team.harbor.store.order.model.RefundState state, String transactionRef) { }
    public record Allocation(UUID warehouseId, int quantity, ReservationState state, String warehouseName) {
        public Allocation(UUID warehouseId,int quantity,ReservationState state){this(warehouseId,quantity,state,"Warehouse");}
    }
    public record Event(long sequence, DeliveryStage stage, Instant occurredAt, boolean applied) { }
    public record Notification(NotificationType type, NotificationStatus status) { }
}
