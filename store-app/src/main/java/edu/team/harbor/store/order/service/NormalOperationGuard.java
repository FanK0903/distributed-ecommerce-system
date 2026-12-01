package edu.team.harbor.store.order.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.*;

@Service
public class NormalOperationGuard {
    private final CancellationRecordRepository cancellations;
    private final RefundRecordRepository refunds;
    private final OrderAllocationRepository allocations;
    private final PaymentRecordRepository payments;
    private final DeliveryRecordRepository deliveries;
    private final OrderDeliveryAddressRepository addresses;
    private final ExternalOperationRepository operations;
    private final OrderSagaRepository sagas;
    public NormalOperationGuard(OrderAllocationRepository allocations, PaymentRecordRepository payments, DeliveryRecordRepository deliveries,
            OrderDeliveryAddressRepository addresses, ExternalOperationRepository operations, OrderSagaRepository sagas, CancellationRecordRepository cancellations, RefundRecordRepository refunds) {
        this.cancellations=cancellations; this.refunds=refunds; this.allocations = allocations; this.payments = payments; this.deliveries = deliveries; this.addresses = addresses; this.operations = operations; this.sagas = sagas;
    }
    public void beforeSend(StoreOrder order, ExternalOperation operation) {
        if (operation.getBusinessKey().startsWith("compensation:")) { compensation(order,operation); return; }
        if (!operation.getBusinessKey().startsWith("normal:")) return; // Generic P03 infrastructure intents have their own caller-owned policies.
        require(!order.isCancelRequested() && order.getStatus() == OrderStatus.PROCESSING && addresses.findByOrderId(order.getId()).isPresent());
        var parts = allocations.findByOrderIdOrderByWarehouseIdAsc(order.getId());
        require(!parts.isEmpty() && parts.stream().mapToLong(OrderAllocation::getQuantity).sum() == order.getQuantity());
        SagaStep step = sagas.findByOrderId(order.getId()).orElseThrow().getStep();
        if (operation.getType() == OperationType.WAREHOUSE_RESERVE) {
            require(step == SagaStep.RESERVING && parts.stream().anyMatch(p -> p.getReserveOperationId().equals(operation.getOperationId()) && p.getWarehouseId().equals(operation.getTargetId()) && p.getQuantity() > 0)); return;
        }
        if (operation.getType() == OperationType.BANK_TRANSFER) {
            var payment = payments.findByOrderId(order.getId()).orElseThrow();
            require(step == SagaStep.PAYING && payment.getOperationId().equals(operation.getOperationId()) && payment.getAmount().compareTo(order.getTotalAmount()) == 0
                    && payment.getCurrency().equals(order.getCurrency()) && parts.stream().allMatch(p -> p.getState() == ReservationState.RESERVED && p.getReservationRef() != null)); return;
        }
        var payment = payments.findByOrderId(order.getId()).orElseThrow();
        require(payment.getStatus() == OperationStatus.SUCCEEDED && payment.getTransactionRef() != null && operations.findByOperationId(payment.getOperationId()).orElseThrow().getState() == OperationState.SUCCEEDED);
        var delivery = deliveries.findByOrderId(order.getId()).orElseThrow();
        if (operation.getType() == OperationType.DELIVERY_REQUEST) {
            require(step == SagaStep.DISPATCHING && delivery.getRequestId().equals(operation.getOperationId()) && parts.stream().allMatch(p -> p.getState() == ReservationState.RESERVED));
            if (delivery.getFirstSendAttemptAt() == null) delivery.setFirstSendAttemptAt(Instant.now()); return;
        }
        require(step == SagaStep.FINALISING && delivery.isPickupArranged() && delivery.getPickupScheduledAt() != null && delivery.getDeliveryRef() != null
                && operations.findByOperationId(delivery.getRequestId()).orElseThrow().getState() == OperationState.SUCCEEDED);
        if (operation.getType() == OperationType.WAREHOUSE_COMMIT) {
            require(parts.stream().anyMatch(p -> p.getCommitOperationId().equals(operation.getOperationId()) && p.getWarehouseId().equals(operation.getTargetId()) && p.getState() == ReservationState.RESERVED)); return;
        }
        require(operation.getType() == OperationType.DELIVERY_READY && delivery.getReadyOperationId().equals(operation.getOperationId()) && delivery.getRequestId().equals(operation.getResourceId())
                && parts.stream().allMatch(p -> p.getState() == ReservationState.COMMITTED && operations.findByOperationId(p.getCommitOperationId()).orElseThrow().getState() == OperationState.SUCCEEDED));
    }
    private void compensation(StoreOrder order, ExternalOperation operation) {
        var row=cancellations.findByOrderId(order.getId()).orElseThrow();
        require(order.isCancelRequested() && sagas.findByOrderId(order.getId()).orElseThrow().getStep()==SagaStep.COMPENSATING);
        if (operation.getType()==OperationType.DELIVERY_ABORT) { require(row.getState()==CancellationState.PENDING_ELIGIBILITY); return; }
        require(row.getState()==CancellationState.ACCEPTED);
        if (operation.getType()==OperationType.DELIVERY_STOP) return;
        if (operation.getType()==OperationType.BANK_REFUND) {
            var refund=refunds.findByOrderId(order.getId()).orElseThrow(); var payment=payments.findByOrderId(order.getId()).orElseThrow();
            require(refund.getOperationId().equals(operation.getOperationId()) && refund.getAmount().compareTo(payment.getAmount())==0
                    && refund.getCurrency().equals(payment.getCurrency()) && refund.getOriginalTransactionRef().equals(payment.getTransactionRef())
                    && operations.findByOperationId(payment.getOperationId()).orElseThrow().getState()==OperationState.SUCCEEDED); return;
        }
        require(row.isDeliverySafe() && (operation.getType()==OperationType.WAREHOUSE_RELEASE || operation.getType()==OperationType.WAREHOUSE_RESTORE));
    }
    private void require(boolean valid) { if (!valid) throw new IllegalStateException("Normal order mutation prerequisites are not confirmed."); }
}
