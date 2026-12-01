package edu.team.harbor.store.order.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.notification.service.NotificationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Adapted classroom transaction-record skeleton; provider owns the actual ledger. */
@Service
public class RefundService {
    private final PaymentRecordRepository payments;
    private final RefundRecordRepository refunds;
    private final ExternalOperationRepository operations;
    private final WorkflowTransactionService workflow;
    private final NotificationService notifications;
    private final PayloadCodec codec;
    public RefundService(PaymentRecordRepository payments, RefundRecordRepository refunds, ExternalOperationRepository operations,
            WorkflowTransactionService workflow, NotificationService notifications, PayloadCodec codec) {
        this.payments=payments; this.refunds=refunds; this.operations=operations; this.workflow=workflow; this.notifications=notifications; this.codec=codec;
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean progress(StoreOrder order) {
        var payment=payments.findByOrderId(order.getId());
        var id=NormalOrderTransactionService.id(order.getId(),"refund");
        if (payment.isEmpty()) return notRequired(order,id);
        var p=payment.get(); var transfer=operations.findByOperationId(p.getOperationId()).orElseThrow();
        if (transfer.getState()==OperationState.SUCCEEDED) {
            var result=codec.read(transfer.getResponseJson(),TransferResult.class); codec.validate(result);
            if (!p.getOperationId().equals(result.getOperationId()) || result.getStatus()!=OperationStatus.SUCCEEDED
                    || result.getMoney().getAmount().compareTo(p.getAmount())!=0 || !p.getCurrency().equals(result.getMoney().getCurrency())) throw new IllegalStateException("Payment evidence conflict.");
            p.setStatus(OperationStatus.SUCCEEDED); p.setTransactionRef(result.getTransactionRef());
        } else if (transfer.getState()==OperationState.DECLINED || transfer.getState()==OperationState.CANCELLED) {
            p.setStatus(transfer.getState()==OperationState.DECLINED ? OperationStatus.DECLINED : OperationStatus.CANCELLED);
            return notRequired(order,id);
        } else {
            p.setStatus(OperationStatus.UNKNOWN);
            if (transfer.getState()==OperationState.MANUAL_REVIEW) notifications.refund(order.getId(),id,NotificationType.REFUND_REVIEW);
            return false;
        }
        var row=refunds.findByOrderId(order.getId()).orElseGet(() -> {
            var r=new RefundRecord(); r.setOrder(order); r.setOperationId(id); r.setAmount(p.getAmount()); r.setCurrency(p.getCurrency());
            r.setOriginalTransactionRef(p.getTransactionRef()); r.setState(RefundState.PENDING); return refunds.save(r);
        });
        // A late authoritative payment replaces the previous no-refund decision, using the same refund ID.
        if (row.getState()==RefundState.NOT_REQUIRED) {
            throw new IllegalStateException("Late payment requires refund record reconciliation.");
        }
        if (!p.getTransactionRef().equals(row.getOriginalTransactionRef())) throw new IllegalStateException("Refund reference conflict.");
        workflow.prepare(order.getId(),"compensation:refund",id,OperationType.BANK_REFUND,SagaStep.COMPENSATING,null,null,
                new RefundCommand(id,order.getId(),row.getOriginalTransactionRef(),new Money(row.getAmount(),row.getCurrency()),"ORDER_CANCELLED"));
        notifications.refund(order.getId(),id,NotificationType.REFUND_PENDING);
        var op=operations.findByOperationId(id).orElseThrow();
        if (op.getState()==OperationState.SUCCEEDED) {
            var result=codec.read(op.getResponseJson(),RefundResult.class); codec.validate(result);
            if (!id.equals(result.getOperationId()) || result.getStatus()!=OperationStatus.SUCCEEDED || !row.getOriginalTransactionRef().equals(result.getOriginalTransactionRef())) throw new IllegalStateException("Refund evidence conflict.");
            row.setState(RefundState.SUCCEEDED); row.setRefundTransactionRef(result.getRefundTransactionRef());
            notifications.refund(order.getId(),id,NotificationType.REFUND_SUCCEEDED); return true;
        }
        if (op.getState()==OperationState.MANUAL_REVIEW || op.getState()==OperationState.DECLINED || op.getState()==OperationState.CANCELLED) {
            row.setState(RefundState.MANUAL_REVIEW); notifications.refund(order.getId(),id,NotificationType.REFUND_REVIEW);
        } else row.setState(RefundState.PENDING);
        return false;
    }
    private boolean notRequired(StoreOrder order, java.util.UUID id) {
        // Absence of an outbound payment intent or a definitive no-effect outcome is sufficient.
        // Keep no-refund as a derived state: no immutable refund snapshot exists before a confirmed debit.
        notifications.refund(order.getId(),id,NotificationType.REFUND_NOT_REQUIRED); return true;
    }
}
