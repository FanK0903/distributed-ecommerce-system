package edu.team.harbor.store.order.service;

import edu.team.harbor.store.catalog.service.ProductService;
import edu.team.harbor.store.dto.PageDTO;
import edu.team.harbor.store.errors.StoreException;
import edu.team.harbor.store.order.dto.*;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.messaging.repository.DeliveryEventRecordRepository;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import edu.team.harbor.store.order.repository.StoreOrderRepository;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
@Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
public class OrderQueryService {
    private final WarehouseRegistryRepository warehouses;
    private final OrderDeliveryAddressRepository addresses;
    private final CancellationRecordRepository cancellations;
    private final RefundRecordRepository refunds;
    private final OrderSagaRepository sagas;
    private final OrderAllocationRepository allocations;
    private final PaymentRecordRepository payments;
    private final DeliveryRecordRepository deliveries;
    private final DeliveryEventRecordRepository events;
    private final NotificationRecordRepository notifications;
    private final PayloadCodec codec;
    private final StoreOrderRepository orders;
    public OrderQueryService(StoreOrderRepository orders, OrderSagaRepository sagas, OrderAllocationRepository allocations, PaymentRecordRepository payments,
            DeliveryRecordRepository deliveries, DeliveryEventRecordRepository events, NotificationRecordRepository notifications, PayloadCodec codec, CancellationRecordRepository cancellations, RefundRecordRepository refunds, WarehouseRegistryRepository warehouses, OrderDeliveryAddressRepository addresses) {
        this.warehouses=warehouses;this.addresses=addresses;
        this.cancellations=cancellations; this.refunds=refunds; this.orders = orders; this.sagas = sagas; this.allocations = allocations; this.payments = payments; this.deliveries = deliveries; this.events = events; this.notifications = notifications; this.codec = codec;
    }
    public PageDTO<OrderDTO> list(UUID userId, int page, int size) {
        return PageDTO.from(orders.findByCustomerIdOrderByCreatedAtDesc(userId,
                ProductService.pageRequest(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"))).map(this::map));
    }
    public OrderDTO detail(UUID userId, UUID id) {
        return orders.findByIdAndCustomerId(id, userId).map(this::map)
                .orElseThrow(() -> new StoreException("ORDER_NOT_FOUND", "Order was not found.", HttpStatus.NOT_FOUND, null, false, true));
    }
    private OrderDTO map(StoreOrder order) {
        var saga = sagas.findByOrderId(order.getId()).orElseThrow();
        var payment = payments.findByOrderId(order.getId()); var delivery = deliveries.findByOrderId(order.getId());
        var allocationRows = allocations.findByOrderIdOrderByWarehouseIdAsc(order.getId()).stream().map(p -> new OrderProgressDTO.Allocation(p.getWarehouseId(), p.getQuantity(), p.getState(),warehouses.findByWarehouseId(p.getWarehouseId()).map(WarehouseRegistry::getCode).orElse("Warehouse"))).toList();
        var eventRows = events.findByOrderIdOrderBySequenceAsc(order.getId()).stream().map(row -> {
            var event = codec.read(row.getPayloadJson(), DeliveryStageChanged.class);
            return new OrderProgressDTO.Event(event.getSequence(), event.getStage(), event.getOccurredAt(), row.isApplied());
        }).toList();
        var notificationRows = notifications.findByOrderId(order.getId()).stream().sorted(java.util.Comparator.comparing(n -> n.getType().name())).map(n -> new OrderProgressDTO.Notification(n.getType(), n.getStatus())).toList();
        var cancellation=cancellations.findByOrderId(order.getId());
        var refund=refunds.findByOrderId(order.getId());
        RefundState refundState=refund.map(RefundRecord::getState).orElse(null);
        if (refundState==null && cancellation.isPresent() && cancellation.get().getState()==CancellationState.ACCEPTED) {
            refundState=payment.isEmpty() || payment.get().getStatus()==OperationStatus.DECLINED || payment.get().getStatus()==OperationStatus.CANCELLED ? RefundState.NOT_REQUIRED : RefundState.UNKNOWN;
        }
        return new OrderDTO(order).withProgress(new OrderProgressDTO(saga.getStep(), saga.getLastErrorCode(), payment.map(PaymentRecord::getStatus).orElse(null),
                delivery.map(DeliveryRecord::getStage).orElse(DeliveryStage.NOT_REQUESTED), delivery.map(DeliveryRecord::isInventoryReady).orElse(false), allocationRows, eventRows, notificationRows,
                cancellation.map(c -> new OrderProgressDTO.Cancellation(c.getSource(),c.getState(),c.isComplete(),c.getAttentionCode())).orElse(null),
                refundState==null ? null : new OrderProgressDTO.Refund(refundState,refund.map(RefundRecord::getRefundTransactionRef).orElse(null)),
                cancellation.isEmpty() && !order.isCancelRequested() && order.getStatus()!=OrderStatus.COMPLETED && delivery.map(d -> d.getFirstSendAttemptAt()==null).orElse(true),
                addresses.findByOrderId(order.getId()).map(a->new OrderProgressDTO.ShippingAddress(a.getAddressLine(),a.getCity(),a.getPostalCode(),a.getCountryCode())).orElse(null)));
    }
}
