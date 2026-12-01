package edu.team.harbor.store.order.service;

import edu.team.harbor.store.errors.StoreException;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.UUID;

@Service
public class CancellationTransactionService {
    private final StoreOrderRepository orders;
    private final OrderSagaRepository sagas;
    private final DeliveryRecordRepository deliveries;
    private final ExternalOperationRepository operations;
    private final CancellationRecordRepository cancellations;
    private final OrderHistoryRepository history;
    public CancellationTransactionService(StoreOrderRepository orders, OrderSagaRepository sagas, DeliveryRecordRepository deliveries,
            ExternalOperationRepository operations, CancellationRecordRepository cancellations, OrderHistoryRepository history) {
        this.orders=orders; this.sagas=sagas; this.deliveries=deliveries; this.operations=operations; this.cancellations=cancellations; this.history=history;
    }
    @Transactional
    public void request(UUID customer, UUID orderId) {
        var order=orders.findByIdForUpdate(orderId).filter(o -> o.getCustomer().getId().equals(customer))
                .orElseThrow(() -> new StoreException("ORDER_NOT_FOUND", "Order was not found.", HttpStatus.NOT_FOUND, null, false, true));
        var old=cancellations.findByOrderId(orderId);
        if (old.isPresent()) { if (old.get().getState()==CancellationState.REJECTED) throw closed(); return; }
        if (order.getStatus()==OrderStatus.COMPLETED) throw closed();
        var saga=sagas.findByOrderIdForUpdate(orderId).orElseThrow();
        var delivery=deliveries.findByOrderId(orderId);
        if (delivery.isPresent() && delivery.get().getFirstSendAttemptAt()!=null) {
            var op=operations.findByOperationId(delivery.get().getRequestId()).orElseThrow();
            if (op.getState()==OperationState.SUCCEEDED || delivery.get().getDeliveryRef()!=null) throw closed();
        }
        var row=new CancellationRecord(); row.setOrder(order); row.setSource("CUSTOMER"); row.setReason("CUSTOMER_REQUEST");
        row.setPreviousStatus(order.getStatus()); row.setPreviousStep(saga.getStep());
        row.setState(delivery.isEmpty() || delivery.get().getFirstSendAttemptAt()==null ? CancellationState.ACCEPTED : CancellationState.PENDING_ELIGIBILITY);
        row.setDeliverySafe(row.getState()==CancellationState.ACCEPTED); cancellations.save(row);
        history.save(new OrderHistory(order,order.getStatus(),OrderStatus.CANCELLING,"CUSTOMER_CANCELLATION_REQUESTED",orderId.toString()));
        order.setCancelRequested(true); order.setStatus(OrderStatus.CANCELLING); saga.setStep(SagaStep.COMPENSATING);
        saga.setLeaseOwner(null); saga.setLeaseUntil(null); saga.setNextAttemptAt(Instant.now());
        if (row.getState()==CancellationState.ACCEPTED) suppressUnsent(orderId);
    }
    public void suppressUnsent(UUID orderId) {
        for (var operation:operations.findByOrderId(orderId)) {
            if (operation.getBusinessKey().startsWith("normal:") && operation.getState()==OperationState.INTENT) {
                operation.setState(OperationState.CANCELLED); operation.setLastErrorCode("LOCAL_CANCELLED_BEFORE_SEND");
            }
        }
    }
    private StoreException closed() { return new StoreException("CANCELLATION_WINDOW_CLOSED","Delivery has been requested. Customer cancellation is unavailable.",HttpStatus.CONFLICT,null,false,true); }
}
