package edu.team.harbor.store.order.service;

import edu.team.harbor.store.config.RecoveryProperties;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.messaging.model.OutboxState;
import edu.team.harbor.store.messaging.repository.OutboxMessageRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
public class RecoveryService {
    private final ExternalOperationRepository operations;
    private final StoreOrderRepository orders;
    private final OrderSagaRepository sagas;
    private final OutboxMessageRepository outbox;
    private final RecoveryRecordRepository recoveries;
    private final RecoveryProperties policy;
    public RecoveryService(ExternalOperationRepository operations, StoreOrderRepository orders, OrderSagaRepository sagas,
            OutboxMessageRepository outbox, RecoveryRecordRepository recoveries, RecoveryProperties policy) {
        this.operations=operations; this.orders=orders; this.sagas=sagas; this.outbox=outbox; this.recoveries=recoveries; this.policy=policy;
    }
    @Transactional
    public void scan() {
        var now=Instant.now();
        for (var id:operations.reviewDue(now,PageRequest.of(0,20))) {
            var order=orders.findByIdForUpdate(operations.orderId(id)).orElseThrow(); var op=operations.lock(id).orElseThrow();
            // Schema/protocol/configuration/gate failures need reviewed repair, not blind retransmission.
            if (op.getState()!=OperationState.MANUAL_REVIEW || !retryable(op.getLastErrorCode())) { op.setNextAttemptAt(now.plusSeconds(policy.getIntervalSeconds())); continue; }
            if (!allow("OPERATION",id,now)) { op.setNextAttemptAt(now.plusSeconds(policy.getIntervalSeconds())); continue; }
            op.setState(OperationState.UNKNOWN); op.setAttempts(0); op.setLeaseToken(null); op.setLeaseUntil(null); op.setNextAttemptAt(now);
            var saga=sagas.findByOrderIdForUpdate(order.getId()).orElseThrow();
            if (saga.getStep()==SagaStep.MANUAL_REVIEW && "OPERATION_REQUIRES_REVIEW".equals(saga.getLastErrorCode())) {
                saga.setStep(order.isCancelRequested() ? SagaStep.COMPENSATING : op.getExpectedStep()); saga.setAttempts(0); saga.setLeaseOwner(null); saga.setLeaseUntil(null); saga.setNextAttemptAt(now);
            }
        }
        for (var id:sagas.stockReviewDue(now,PageRequest.of(0,20))) {
            var order=orders.findByIdForUpdate(id).orElseThrow(); var saga=sagas.findByOrderIdForUpdate(id).orElseThrow();
            if (!order.isCancelRequested() && saga.getStep()==SagaStep.MANUAL_REVIEW && "STOCK_QUERY_REQUIRES_REVIEW".equals(saga.getLastErrorCode()) && allow("STOCK_SCAN",id,now)) {
                saga.setStep(SagaStep.RESERVING); saga.setAttempts(0); saga.setLeaseOwner(null); saga.setLeaseUntil(null); saga.setNextAttemptAt(now);
            } else saga.setNextAttemptAt(now.plusSeconds(policy.getIntervalSeconds()));
        }
        for (var id:outbox.reviewDue(now,PageRequest.of(0,20))) {
            var row=outbox.lock(id).orElseThrow();
            if (row.getState()!=OutboxState.MANUAL_REVIEW) continue;
            if (allow("OUTBOX",id,now)) { row.setState(OutboxState.READY); row.setAttempts(0); row.setLeaseToken(null); row.setLeaseUntil(null); row.setNextAttemptAt(now); }
            else row.setNextAttemptAt(now.plusSeconds(policy.getIntervalSeconds()));
        }
    }
    private boolean allow(String kind, UUID id, Instant now) {
        var row=recoveries.findByKindAndResourceId(kind,id).orElseGet(() -> {
            var r=new RecoveryRecord(); r.setKind(kind); r.setResourceId(id); r.setNextAttemptAt(now); return recoveries.saveAndFlush(r);
        });
        if (row.getRounds()>=policy.getMaxRounds() || row.getCreatedAt().plusSeconds(policy.getWindowSeconds()).isBefore(now) || row.getNextAttemptAt().isAfter(now)) return false;
        row.setRounds(row.getRounds()+1); row.setNextAttemptAt(now.plusSeconds(policy.getIntervalSeconds())); return true;
    }
    private boolean retryable(String reason) {
        return reason!=null && (Set.of("REMOTE_PENDING_LIMIT","LEASE_RECOVERY_LIMIT","NOT_FOUND","REMOTE_NOT_FOUND","CONTROL_RECONCILIATION_REQUIRED","UNCONFIRMED").contains(reason)
                || reason.startsWith("HTTP_") || reason.contains("TIMEOUT") || reason.contains("UNAVAILABLE") || reason.equals("REMOTE_IO_FAILURE") || reason.equals("REMOTE_IO_UNKNOWN") || reason.equals("REMOTE_INTERRUPTED"));
    }
}
