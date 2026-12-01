package edu.team.harbor.store.admin.service;

import edu.team.harbor.store.admin.dto.*;
import edu.team.harbor.store.admin.dto.DiagnosticsDTO.Audit;
import edu.team.harbor.store.admin.model.AdminAction;
import edu.team.harbor.store.admin.repository.AdminActionRepository;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.errors.StoreException;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.messaging.repository.*;
import edu.team.harbor.store.messaging.service.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
@PreAuthorize("hasRole('ADMIN')")
public class AdminActionTransactions {
    private final AdminIdentity identity;
    private final AdminActionRepository audits;
    private final ExternalOperationRepository operations;
    private final StoreOrderRepository orders;
    private final OrderSagaRepository sagas;
    private final OrderAllocationRepository allocations;
    private final OutboxMessageRepository outbox;
    private final MessageFailureRepository failures;
    private final OutboxTransactionService outboxService;
    private final FailureTransactionService failureService;
    private final PayloadCodec codec;
    public AdminActionTransactions(AdminIdentity identity,AdminActionRepository audits,ExternalOperationRepository operations,StoreOrderRepository orders,
            OrderSagaRepository sagas,OrderAllocationRepository allocations,OutboxMessageRepository outbox,MessageFailureRepository failures,
            OutboxTransactionService outboxService,FailureTransactionService failureService,PayloadCodec codec) {
        this.identity=identity;this.audits=audits;this.operations=operations;this.orders=orders;this.sagas=sagas;this.allocations=allocations;this.outbox=outbox;this.failures=failures;this.outboxService=outboxService;this.failureService=failureService;this.codec=codec;
    }
    @Transactional
    public Audit perform(String action,UUID resource,AdminActionRequest request) {
        var actor=identity.current();codec.validate(request);
        String fingerprint=codec.fingerprint(List.of(action,resource,request.expectedVersion(),request.reason()));
        var old=audits.findByRequestId(request.requestId());
        if(old.isPresent()) {
            if(!old.get().getActorId().equals(actor)||!old.get().getFingerprint().equals(fingerprint))throw conflict("ACTION_REQUEST_CONFLICT");
            return new Audit(old.get());
        }
        UUID orderId=null;String before,after;
        switch(action) {
            case "RECONCILE_OPERATION" -> {
                orderId=operations.orderId(resource);if(orderId==null)throw missing();
                var order=orders.findByIdForUpdate(orderId).orElseThrow();var op=operations.lock(resource).orElseThrow();version(op.getVersion(),request);
                if(op.getState()!=OperationState.MANUAL_REVIEW)throw conflict("OPERATION_NOT_REVIEWABLE");
                before=op.getState().name();op.setState(OperationState.UNKNOWN);op.setAttempts(0);op.setLeaseToken(null);op.setLeaseUntil(null);op.setNextAttemptAt(Instant.now());
                var saga=sagas.findByOrderIdForUpdate(orderId).orElseThrow();
                if(saga.getStep()==SagaStep.MANUAL_REVIEW && "OPERATION_REQUIRES_REVIEW".equals(saga.getLastErrorCode())) {
                    saga.setStep(order.isCancelRequested()?SagaStep.COMPENSATING:op.getExpectedStep());saga.setNextAttemptAt(Instant.now());saga.setLeaseOwner(null);saga.setLeaseUntil(null);saga.setAttempts(0);
                }
                after=op.getState().name();
            }
            case "RETRY_STOCK_SCAN" -> {
                orderId=resource;var order=orders.findByIdForUpdate(orderId).orElseThrow(AdminActionTransactions::missing);var saga=sagas.findByOrderIdForUpdate(orderId).orElseThrow();version(saga.getVersion(),request);
                if(order.isCancelRequested() || saga.getStep()!=SagaStep.MANUAL_REVIEW || !"STOCK_QUERY_REQUIRES_REVIEW".equals(saga.getLastErrorCode()) || !allocations.findByOrderIdOrderByWarehouseIdAsc(orderId).isEmpty())throw conflict("STOCK_SCAN_NOT_RETRYABLE");
                before=saga.getStep().name();saga.setStep(SagaStep.RESERVING);saga.setAttempts(0);saga.setLeaseOwner(null);saga.setLeaseUntil(null);saga.setNextAttemptAt(Instant.now());after=saga.getStep().name();
            }
            case "REPLAY_OUTBOX" -> {
                String correlation=outbox.correlationId(resource).orElseThrow(AdminActionTransactions::missing);
                orderId=lockCorrelation(correlation);var row=outbox.lock(resource).orElseThrow();version(row.getVersion(),request);
                if(row.getState()!=OutboxState.MANUAL_REVIEW)throw conflict("OUTBOX_NOT_REPLAYABLE");before=row.getState().name();outboxService.replay(resource);after=row.getState().name();
            }
            case "REPLAY_FAILURE" -> {
                String correlation=failures.correlationId(resource).orElseThrow(AdminActionTransactions::missing);
                orderId=lockCorrelation(correlation);var row=failures.lock(resource).orElseThrow();version(row.getVersion(),request);
                if(row.getState()!=FailureState.DEAD_LETTER)throw conflict("MESSAGE_NOT_REPLAYABLE");before=row.getState().name();failureService.replay(resource);after=row.getState().name();
            }
            default -> throw conflict("UNSUPPORTED_ADMIN_ACTION");
        }
        var audit=new AdminAction();audit.setActorId(actor);audit.setRequestId(request.requestId());audit.setResourceId(resource);audit.setOrderId(orderId);
        audit.setAction(action);audit.setPreviousState(before);audit.setNextState(after);audit.setReason(request.reason());audit.setFingerprint(fingerprint);
        audits.saveAndFlush(audit);return new Audit(audit);
    }
    private UUID lockCorrelation(String correlation) {
        try { UUID id=UUID.fromString(correlation);return orders.findByIdForUpdate(id).map(StoreOrder::getId).orElse(null); }
        catch(IllegalArgumentException exception){return null;}
    }
    private void version(long current,AdminActionRequest request){if(current!=request.expectedVersion())throw conflict("STALE_ADMIN_ACTION");}
    private static StoreException missing(){return new StoreException("DIAGNOSTIC_NOT_FOUND","Diagnostic record was not found.",HttpStatus.NOT_FOUND,null,false,true);}
    private static StoreException conflict(String code){return new StoreException(code,"The record changed or is not eligible for this action. Refresh diagnostics before retrying.",HttpStatus.CONFLICT,null,false,true);}
}
