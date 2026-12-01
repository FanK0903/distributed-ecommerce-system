package edu.team.harbor.store.order.service;

import edu.team.harbor.store.config.*;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
public class WorkflowTransactionService {
    private final NormalOperationGuard normalGuard;
    private final ExternalOperationRepository operations;
    private final OperationAttemptRepository attempts;
    private final StoreOrderRepository orders;
    private final OrderSagaRepository sagas;
    private final PayloadCodec codec;
    private final InfrastructureProperties policy;
    public WorkflowTransactionService(ExternalOperationRepository operations, OperationAttemptRepository attempts,
            StoreOrderRepository orders, OrderSagaRepository sagas, PayloadCodec codec, InfrastructureProperties policy, NormalOperationGuard normalGuard) {
        this.normalGuard = normalGuard; this.operations = operations; this.attempts = attempts; this.orders = orders; this.sagas = sagas; this.codec = codec; this.policy = policy;
    }

    @Transactional
    public UUID prepare(UUID orderId, String businessKey, UUID operationId, OperationType type, SagaStep expected,
            UUID targetId, UUID resourceId, Object command) {
        codec.validate(command);
        if (businessKey == null || businessKey.isBlank() || businessKey.length() > 255 || operationId == null || type == null || expected == null) throw new IllegalArgumentException("Invalid operation intent.");
        var order = orders.findByIdForUpdate(orderId).orElseThrow();
        String json = codec.json(command), fingerprint = codec.fingerprint(command);
        var old = operations.findByOrderIdAndBusinessKey(orderId, businessKey);
        if (old.isPresent()) {
            var saved = old.get();
            if (!saved.getOperationId().equals(operationId) || saved.getType() != type || saved.getExpectedStep() != expected
                    || !Objects.equals(saved.getTargetId(), targetId) || !Objects.equals(saved.getResourceId(), resourceId)
                    || !saved.getRequestFingerprint().equals(fingerprint)) throw new IllegalArgumentException("Operation intent conflicts with stored data.");
            return saved.getOperationId();
        }
        var saga = sagas.findByOrderId(orderId).orElseThrow();
        if (saga.getStep() != expected) throw new IllegalStateException("Saga step changed before intent preparation.");
        var operation = new ExternalOperation();
        operation.setOrder(order); operation.setBusinessKey(businessKey); operation.setOperationId(operationId);
        operation.setType(type); operation.setExpectedStep(expected); operation.setTargetId(targetId); operation.setResourceId(resourceId);
        operation.setRequestJson(json); operation.setRequestFingerprint(fingerprint); operation.setState(OperationState.INTENT);
        operation.setNextAttemptAt(Instant.now()); operations.saveAndFlush(operation);
        return operationId;
    }

    @Transactional
    public Optional<Claim> claimNext() {
        var now = Instant.now();
        var candidates = operations.due(List.of(OperationState.INTENT, OperationState.PENDING, OperationState.UNKNOWN), now, PageRequest.of(0, 1));
        if (candidates.isEmpty()) return Optional.empty();
        var order = orders.findByIdForUpdate(operations.orderId(candidates.get(0))).orElseThrow();
        var operation = operations.lock(candidates.get(0)).orElseThrow();
        if (operation.getState() == OperationState.IN_FLIGHT && operation.getLeaseUntil().isAfter(now)) return Optional.empty();
        if (operation.getState() != OperationState.IN_FLIGHT && (!List.of(OperationState.INTENT, OperationState.PENDING, OperationState.UNKNOWN).contains(operation.getState()) || operation.getNextAttemptAt().isAfter(now))) return Optional.empty();
        if (operation.getAttempts() >= policy.getMaxAttempts()) {
            operation.setState(OperationState.MANUAL_REVIEW); operation.setLastErrorCode("LEASE_RECOVERY_LIMIT");
            operation.setLeaseToken(null); operation.setLeaseUntil(null); return Optional.empty();
        }
        boolean queryOnly = operation.getState() != OperationState.INTENT;
        if (!queryOnly && order.isCancelRequested() && operation.getBusinessKey().startsWith("normal:")) {
            operation.setNextAttemptAt(now.plusSeconds(1)); return Optional.empty();
        }
        if (!queryOnly) {
            try { normalGuard.beforeSend(order, operation); }
            catch (RuntimeException exception) { operation.setState(OperationState.MANUAL_REVIEW); operation.setLastErrorCode("NORMAL_MUTATION_GATE_REJECTED"); return Optional.empty(); }
        }
        operation.setState(OperationState.IN_FLIGHT); operation.setLeaseToken(UUID.randomUUID()); operation.setLeaseUntil(now.plus(policy.getLeaseDuration()));
        operation.setAttempts(operation.getAttempts() + 1); operations.flush();
        return Optional.of(new Claim(operation.getOperationId(), operation.getOrder().getId(), operation.getType(), operation.getTargetId(),
                operation.getResourceId(), operation.getRequestJson(), operation.getLeaseToken(), queryOnly));
    }

    @Transactional
    public boolean complete(Claim claim, Outcome outcome) {
        orders.findByIdForUpdate(claim.orderId()).orElseThrow();
        var operation = operations.lock(claim.operationId()).orElseThrow();
        if (attempts.existsByOperationIdAndLeaseToken(claim.operationId(), claim.leaseToken())) return false;
        boolean applies = Objects.equals(operation.getLeaseToken(), claim.leaseToken()) && operation.getState() == OperationState.IN_FLIGHT;
        var attempt = new OperationAttempt();
        attempt.setOperationId(claim.operationId()); attempt.setLeaseToken(claim.leaseToken()); attempt.setState(outcome.state());
        attempt.setResponseJson(outcome.json()); attempt.setReasonCode(outcome.reasonCode()); attempt.setApplied(applies); attempts.save(attempt);
        if (!applies) {
            if (operation.getBusinessKey().startsWith("normal:") && operation.getType()==OperationType.BANK_TRANSFER
                    && operation.getState()!=OperationState.SUCCEEDED && outcome.state()==OperationState.SUCCEEDED) {
                var result=codec.read(outcome.json(),edu.team.harbor.contracts.TransferResult.class); codec.validate(result);
                var command=codec.read(operation.getRequestJson(),edu.team.harbor.contracts.TransferCommand.class);
                if (!operation.getOperationId().equals(result.getOperationId()) || result.getStatus()!=edu.team.harbor.contracts.OperationStatus.SUCCEEDED
                        || result.getMoney().getAmount().compareTo(command.getMoney().getAmount())!=0 || !result.getMoney().getCurrency().equals(command.getMoney().getCurrency())) throw new IllegalArgumentException("Late payment evidence conflict.");
                operation.setState(OperationState.UNKNOWN); operation.setAttempts(0); operation.setNextAttemptAt(Instant.now()); operation.setLeaseToken(null); operation.setLeaseUntil(null);
                var order=orders.findById(claim.orderId()).orElseThrow();
                if (order.isCancelRequested()) { var saga=sagas.findByOrderIdForUpdate(claim.orderId()).orElseThrow(); saga.setStep(SagaStep.COMPENSATING); saga.setNextAttemptAt(Instant.now()); }
            }
            return false;
        }
        OperationState state = outcome.state();
        if ((state == OperationState.PENDING || state == OperationState.UNKNOWN) && operation.getAttempts() >= policy.getMaxAttempts()) state = OperationState.MANUAL_REVIEW;
        operation.setState(state); operation.setResponseJson(outcome.json()); operation.setLastErrorCode(state==OperationState.MANUAL_REVIEW && outcome.reasonCode()==null ? "REMOTE_PENDING_LIMIT" : outcome.reasonCode());
        operation.setNextAttemptAt(Instant.now().plus(policy.backoff(operation.getAttempts())));
        operation.setLeaseToken(null); operation.setLeaseUntil(null);
        return true;
    }

    @Transactional
    public void advanceSaga(UUID orderId, SagaStep expected, SagaStep next, Collection<UUID> requiredOperations) {
        var order = orders.findByIdForUpdate(orderId).orElseThrow();
        var saga = sagas.findByOrderIdForUpdate(orderId).orElseThrow();
        if (order.isCancelRequested() || saga.getStep() != expected || requiredOperations == null || requiredOperations.isEmpty()) throw new IllegalStateException("Saga advancement guard failed.");
        for (UUID id : requiredOperations) {
            var op = operations.findByOperationId(id).orElseThrow();
            if (!op.getOrder().getId().equals(orderId) || op.getExpectedStep() != expected || op.getState() != OperationState.SUCCEEDED) throw new IllegalStateException("Required operation has not succeeded.");
        }
        if (!allowedNext(expected, next)) throw new IllegalStateException("Unsupported saga transition.");
        saga.setStep(next); saga.setAttempts(0); saga.setNextAttemptAt(Instant.now()); saga.setLastErrorCode(null);
    }
    private boolean allowedNext(SagaStep from, SagaStep to) {
        return switch (from) {
            case RESERVING -> to == SagaStep.PAYING;
            case PAYING, PAYMENT_UNKNOWN -> to == SagaStep.READY_TO_DISPATCH;
            case READY_TO_DISPATCH -> to == SagaStep.DISPATCHING;
            case DISPATCHING, DISPATCH_UNKNOWN -> to == SagaStep.FINALISING;
            case FINALISING -> to == SagaStep.TRACKING;
            default -> false;
        };
    }
    public record Claim(UUID operationId, UUID orderId, OperationType type, UUID targetId, UUID resourceId, String requestJson, UUID leaseToken, boolean queryOnly) { }
    public record Outcome(OperationState state, String json, String reasonCode) { }
}
