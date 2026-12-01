package edu.team.harbor.store.order.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.notification.service.NotificationService;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

/** Tutorial-4 rollback branch adapted to independent, durable, idempotent compensation intents. */
@Service
public class CompensationService {
    private final StoreOrderRepository orders;
    private final OrderSagaRepository sagas;
    private final CancellationRecordRepository cancellations;
    private final DeliveryRecordRepository deliveries;
    private final OrderAllocationRepository allocations;
    private final ExternalOperationRepository operations;
    private final WorkflowTransactionService workflow;
    private final CancellationTransactionService cancellation;
    private final RefundService refunds;
    private final NotificationService notifications;
    private final OrderHistoryRepository history;
    private final PayloadCodec codec;
    public CompensationService(StoreOrderRepository orders, OrderSagaRepository sagas, CancellationRecordRepository cancellations,
            DeliveryRecordRepository deliveries, OrderAllocationRepository allocations, ExternalOperationRepository operations,
            WorkflowTransactionService workflow, CancellationTransactionService cancellation, RefundService refunds,
            NotificationService notifications, OrderHistoryRepository history, PayloadCodec codec) {
        this.orders=orders; this.sagas=sagas; this.cancellations=cancellations; this.deliveries=deliveries; this.allocations=allocations;
        this.operations=operations; this.workflow=workflow; this.cancellation=cancellation; this.refunds=refunds; this.notifications=notifications; this.history=history; this.codec=codec;
    }
    @Transactional(readOnly=true)
    public Optional<UUID> nextDue() {
        return sagas.compensationDue(Instant.now(),PageRequest.of(0,1)).stream().findFirst();
    }
    @Transactional
    public void markReview(UUID orderId) {
        orders.findByIdForUpdate(orderId).orElseThrow(); var saga=sagas.findByOrderIdForUpdate(orderId).orElseThrow();
        if (saga.getStep()!=SagaStep.COMPENSATING) return;
        saga.setStep(SagaStep.MANUAL_REVIEW); saga.setLastErrorCode("COMPENSATION_EVIDENCE_REVIEW");
        cancellations.findByOrderId(orderId).ifPresent(row -> { row.setComplete(false); row.setAttentionCode("COMPENSATION_EVIDENCE_REVIEW"); });
    }
    @Transactional
    public boolean workOne() {
        var due=sagas.compensationDue(Instant.now(),PageRequest.of(0,1)); if (due.isEmpty()) return false;
        var order=orders.findByIdForUpdate(due.get(0)).orElseThrow(); var saga=sagas.findByOrderIdForUpdate(order.getId()).orElseThrow();
        if (saga.getStep()!=SagaStep.COMPENSATING || saga.getNextAttemptAt().isAfter(Instant.now())) return true;
        var row=cancellations.findByOrderId(order.getId()).orElseGet(() -> {
            var c=new CancellationRecord(); c.setOrder(order); c.setSource("SYSTEM"); c.setReason(saga.getLastErrorCode()==null ? "SYSTEM_FAILURE" : saga.getLastErrorCode());
            c.setPreviousStatus(order.getStatus()); c.setPreviousStep(saga.getStep()); c.setState(CancellationState.ACCEPTED); return cancellations.save(c);
        });
        row.setComplete(false); order.setCancelRequested(true); saga.setLeaseOwner(null); saga.setLeaseUntil(null);
        boolean deliverySafe=delivery(order,saga,row);
        if (row.getState()==CancellationState.REJECTED) return true;
        if (row.getState()==CancellationState.PENDING_ELIGIBILITY) { waitFor(saga,row,"CANCELLATION_ELIGIBILITY_UNKNOWN"); return true; }
        cancellation.suppressUnsent(order.getId());
        if (order.getStatus()!=OrderStatus.CANCELLED) {
            history.save(new OrderHistory(order,order.getStatus(),OrderStatus.CANCELLED,row.getReason(),order.getId().toString())); order.setStatus(OrderStatus.CANCELLED);
        }
        notifications.cancellation(order.getId());
        boolean moneyDone=refunds.progress(order);
        boolean stockDone=deliverySafe;
        if (deliverySafe) for (var part:allocations.findByOrderIdOrderByWarehouseIdAsc(order.getId())) stockDone=stock(order,row,part) && stockDone;
        if (stockDone && moneyDone) {
            row.setComplete(true); row.setAttentionCode(null); saga.setStep(SagaStep.DONE); saga.setLastErrorCode(null);
            history.save(new OrderHistory(order,order.getStatus(),order.getStatus(),"COMPENSATION_CONFIRMED",order.getId().toString()));
        } else waitFor(saga,row,!deliverySafe ? "DELIVERY_STOP_UNCONFIRMED" : "COMPENSATION_UNCONFIRMED");
        return true;
    }
    private boolean delivery(StoreOrder order, OrderSaga saga, CancellationRecord row) {
        if (row.isDeliverySafe()) return true;
        var found=deliveries.findByOrderId(order.getId());
        if (found.isEmpty() || found.get().getFirstSendAttemptAt()==null) { row.setDeliverySafe(true); return true; }
        var delivery=found.get();
        boolean pending=row.getState()==CancellationState.PENDING_ELIGIBILITY;
        String key=pending ? "abort" : "stop";
        UUID id=NormalOrderTransactionService.id(order.getId(),key);
        workflow.prepare(order.getId(),"compensation:"+key,id,pending ? OperationType.DELIVERY_ABORT : OperationType.DELIVERY_STOP,
                SagaStep.COMPENSATING,null,delivery.getRequestId(),new DeliveryControlCommand(id,order.getId(),row.getReason(),List.of()));
        var op=operations.findByOperationId(id).orElseThrow();
        if (pending && op.getState()==OperationState.DECLINED) {
            // Abort refusal is proof the request was already accepted; resume its original workflow.
            var receipt=codec.read(op.getResponseJson(),DeliveryReceipt.class); codec.validate(receipt);
            if (receipt.getControl()==null || !id.equals(receipt.getControl().getOperationId()) || !"ABORT_IF_UNACCEPTED".equals(receipt.getControl().getAction())
                    || !"ALREADY_ACCEPTED".equals(receipt.getReasonCode())) { row.setAttentionCode("ABORT_REFUSAL_UNCONFIRMED"); return false; }
            row.setState(CancellationState.REJECTED); row.setComplete(true); row.setAttentionCode("CANCELLATION_WINDOW_CLOSED");
            order.setCancelRequested(false); order.setStatus(row.getPreviousStatus()); saga.setStep(row.getPreviousStep()); saga.setAttempts(0); saga.setNextAttemptAt(Instant.now()); saga.setLastErrorCode(null);
            history.save(new OrderHistory(order,OrderStatus.CANCELLING,order.getStatus(),"CUSTOMER_CANCELLATION_REJECTED",order.getId().toString())); return false;
        }
        if (op.getState()!=OperationState.SUCCEEDED) return false;
        var receipt=codec.read(op.getResponseJson(),DeliveryReceipt.class); codec.validate(receipt); var proof=receipt.getControl();
        if (!delivery.getRequestId().equals(receipt.getRequestId()) || proof==null || !id.equals(proof.getOperationId()) || !proof.isRequestFenced()
                || !(pending ? "ABORT_IF_UNACCEPTED".equals(proof.getAction()) && !proof.isPickedUp() : "SYSTEM_STOP".equals(proof.getAction()) && proof.isSystemStopped())) throw new IllegalStateException("Delivery fence evidence conflict.");
        row.setPickedUp(proof.isPickedUp()); row.setDeliverySafe(true); row.setState(CancellationState.ACCEPTED); return true;
    }
    private boolean stock(StoreOrder order, CancellationRecord row, OrderAllocation part) {
        var reserve=operations.findByOperationId(part.getReserveOperationId()).orElseThrow();
        if (reserve.getState()==OperationState.CANCELLED || reserve.getState()==OperationState.DECLINED) return true;
        if (reserve.getState()!=OperationState.SUCCEEDED) return false;
        var initial=codec.read(reserve.getResponseJson(),ReservationResult.class); codec.validate(initial);
        if (!part.getReserveOperationId().equals(initial.getOperationId()) || initial.getQuantity()!=part.getQuantity() || initial.getState()!=ReservationState.RESERVED) throw new IllegalStateException("Reservation evidence conflict.");
        part.setReservationRef(initial.getReservationRef());
        var commit=operations.findByOperationId(part.getCommitOperationId());
        boolean committed=false;
        if (commit.isPresent() && commit.get().getState()!=OperationState.CANCELLED && commit.get().getState()!=OperationState.DECLINED) {
            if (commit.get().getState()!=OperationState.SUCCEEDED) return false;
            var fact=codec.read(commit.get().getResponseJson(),ReservationResult.class); codec.validate(fact);
            if (fact.getState()!=ReservationState.COMMITTED || fact.getQuantity()!=part.getQuantity() || !part.getReservationRef().equals(fact.getReservationRef())
                    || !(part.getCommitOperationId().equals(fact.getOperationId()) || part.getReserveOperationId().equals(fact.getOperationId()))) throw new IllegalStateException("Commit evidence conflict.");
            committed=true;
        }
        String action=committed ? "restore" : "release"; UUID id=NormalOrderTransactionService.id(order.getId(),action+":"+part.getWarehouseId());
        boolean simulated=committed && row.isPickedUp();
        workflow.prepare(order.getId(),"compensation:"+action+":"+part.getWarehouseId(),id,committed ? OperationType.WAREHOUSE_RESTORE : OperationType.WAREHOUSE_RELEASE,
                SagaStep.COMPENSATING,part.getWarehouseId(),null,new InventoryOperationCommand(id,order.getId(),part.getReserveOperationId(),part.getReservationRef(),simulated ? "SIMULATED_LOST_STOCK_RESTORATION" : "ORDER_CANCELLED",simulated));
        var op=operations.findByOperationId(id).orElseThrow(); if (op.getState()!=OperationState.SUCCEEDED) return false;
        var result=codec.read(op.getResponseJson(),ReservationResult.class); codec.validate(result);
        var expected=committed ? ReservationState.RESTORED : ReservationState.RELEASED;
        if (result.getState()!=expected || result.getQuantity()!=part.getQuantity() || !part.getReservationRef().equals(result.getReservationRef())
                || !(id.equals(result.getOperationId()) || part.getReserveOperationId().equals(result.getOperationId()))) throw new IllegalStateException("Compensation evidence conflict.");
        part.setState(expected); return true;
    }
    private void waitFor(OrderSaga saga, CancellationRecord row, String reason) {
        row.setAttempts(row.getAttempts()+1); row.setAttentionCode(reason); row.setNextAttemptAt(Instant.now().plusSeconds(Math.min(60,1L << Math.min(row.getAttempts()-1,6))));
        saga.setNextAttemptAt(row.getNextAttemptAt()); saga.setLastErrorCode(reason);
    }
}
