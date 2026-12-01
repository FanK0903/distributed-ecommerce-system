package edu.team.harbor.store.order.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.order.integration.RemoteCallException;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.service.port.*;
import org.springframework.stereotype.Service;
import java.util.Objects;

@Service
public class OperationExecutor {
    private final ReplayAuthorizationService replay;
    private final WarehousePort warehouse;
    private final BankPort bank;
    private final DeliveryPort delivery;
    private final PayloadCodec codec;
    @org.springframework.beans.factory.annotation.Autowired
    public OperationExecutor(WarehousePort warehouse, BankPort bank, DeliveryPort delivery, PayloadCodec codec, ReplayAuthorizationService replay) {
        this.warehouse = warehouse; this.bank = bank; this.delivery = delivery; this.codec = codec; this.replay=replay;
    }
    public OperationExecutor(WarehousePort warehouse, BankPort bank, DeliveryPort delivery, PayloadCodec codec) {
        this(warehouse,bank,delivery,codec,null);
    }
    public WorkflowTransactionService.Outcome execute(WorkflowTransactionService.Claim claim) {
        try {
            Object result = claim.queryOnly() ? recover(claim) : send(claim);
            OperationStatus status;
            if (result instanceof TransferResult transfer) {
                var request = codec.read(claim.requestJson(), TransferCommand.class);
                if (transfer.getStatus() == OperationStatus.SUCCEEDED && (transfer.getMoney().getAmount().compareTo(request.getMoney().getAmount()) != 0
                        || !transfer.getMoney().getCurrency().equals(request.getMoney().getCurrency()))) throw new IllegalArgumentException();
                status = transfer.getStatus();
            } else if (result instanceof RefundResult refund) {
                var request = codec.read(claim.requestJson(), RefundCommand.class);
                if (refund.getStatus() == OperationStatus.SUCCEEDED && !request.getOriginalTransactionRef().equals(refund.getOriginalTransactionRef())) throw new IllegalArgumentException();
                status = refund.getStatus();
            } else if (result instanceof ReservationResult reservation) {
                status = reservation.getStatus();
                if (claim.type() == OperationType.WAREHOUSE_RESERVE && status == OperationStatus.SUCCEEDED
                        && reservation.getQuantity() != codec.read(claim.requestJson(), ReservationCommand.class).getQuantity()) throw new IllegalArgumentException();
                if (claim.queryOnly() && claim.type() != OperationType.WAREHOUSE_RESERVE && status == OperationStatus.SUCCEEDED) {
                    var expected = switch (claim.type()) { case WAREHOUSE_COMMIT -> ReservationState.COMMITTED; case WAREHOUSE_RELEASE -> ReservationState.RELEASED; default -> ReservationState.RESTORED; };
                    if (reservation.getState() != expected) status = OperationStatus.PENDING;
                }
            } else {
                var receipt = (DeliveryReceipt) result; status = receipt.getStatus();
                if (claim.type() != OperationType.DELIVERY_REQUEST && (claim.queryOnly() || claim.type() != OperationType.DELIVERY_READY)) {
                    var proof = receipt.getControl();
                    String action = switch (claim.type()) { case DELIVERY_READY -> "INVENTORY_READY"; case DELIVERY_ABORT -> "ABORT_IF_UNACCEPTED"; default -> "SYSTEM_STOP"; };
                    if (proof == null || !claim.operationId().equals(proof.getOperationId()) || !action.equals(proof.getAction())) throw new IllegalArgumentException();
                    if (status == OperationStatus.SUCCEEDED && !(switch (claim.type()) {
                        case DELIVERY_READY -> proof.isInventoryReady();
                        case DELIVERY_ABORT -> proof.isRequestFenced() && !proof.isPickedUp() && !proof.isSystemStopped();
                        default -> proof.isRequestFenced() && proof.isSystemStopped();
                    })) throw new IllegalArgumentException();
                }
            }
            return new WorkflowTransactionService.Outcome(map(status), codec.json(result), null);
        } catch (RemoteCallException exception) {
            var state = exception.getKind() == RemoteCallException.Kind.CONFIGURATION || exception.getKind() == RemoteCallException.Kind.PROTOCOL ? OperationState.MANUAL_REVIEW : OperationState.UNKNOWN;
            return new WorkflowTransactionService.Outcome(state, null, exception.getReasonCode());
        } catch (RuntimeException exception) {
            return new WorkflowTransactionService.Outcome(OperationState.MANUAL_REVIEW, null, "INVALID_OPERATION_OR_RESULT");
        }
    }
    private Object recover(WorkflowTransactionService.Claim claim) {
        Object result;
        try { result=query(claim); }
        catch (RemoteCallException exception) {
            if (exception.getKind()==RemoteCallException.Kind.NOT_FOUND && replay!=null && replay.allowed(claim)) return send(claim);
            throw exception;
        }
        if (result instanceof ReservationResult reservation && reservation.getStatus()==OperationStatus.SUCCEEDED) {
            boolean previous=switch(claim.type()) {
                case WAREHOUSE_COMMIT, WAREHOUSE_RELEASE -> reservation.getState()==ReservationState.RESERVED;
                case WAREHOUSE_RESTORE -> reservation.getState()==ReservationState.COMMITTED;
                default -> false;
            };
            if(previous && replay!=null && replay.allowed(claim))return send(claim);
        }
        return result;
    }
    private Object send(WorkflowTransactionService.Claim c) {
        return switch (c.type()) {
            case BANK_TRANSFER -> bank.transferFunds(command(c, TransferCommand.class));
            case BANK_REFUND -> bank.refundPayment(command(c, RefundCommand.class));
            case WAREHOUSE_RESERVE -> warehouse.reserveStock(c.targetId(), command(c, ReservationCommand.class));
            case WAREHOUSE_COMMIT -> warehouse.commitReservation(c.targetId(), command(c, InventoryOperationCommand.class));
            case WAREHOUSE_RELEASE -> warehouse.releaseReservation(c.targetId(), command(c, InventoryOperationCommand.class));
            case WAREHOUSE_RESTORE -> warehouse.restoreStock(c.targetId(), command(c, InventoryOperationCommand.class));
            case DELIVERY_REQUEST -> delivery.requestDelivery(command(c, DeliveryRequest.class));
            case DELIVERY_READY -> delivery.confirmInventoryReady(c.resourceId(), command(c, DeliveryControlCommand.class));
            case DELIVERY_ABORT -> delivery.abortIfUnaccepted(c.resourceId(), command(c, DeliveryControlCommand.class));
            case DELIVERY_STOP -> delivery.stopForSystemFailure(c.resourceId(), command(c, DeliveryControlCommand.class));
        };
    }
    private Object query(WorkflowTransactionService.Claim c) {
        return switch (c.type()) {
            case BANK_TRANSFER -> bank.queryTransfer(c.operationId());
            case BANK_REFUND -> bank.queryRefund(c.operationId());
            case WAREHOUSE_RESERVE -> warehouse.queryReservation(c.targetId(), c.operationId());
            case WAREHOUSE_COMMIT, WAREHOUSE_RELEASE, WAREHOUSE_RESTORE -> warehouse.queryReservation(c.targetId(), codec.read(c.requestJson(), InventoryOperationCommand.class).getReserveOperationId());
            case DELIVERY_REQUEST -> delivery.queryDelivery(c.operationId());
            case DELIVERY_READY, DELIVERY_ABORT, DELIVERY_STOP -> delivery.queryControl(c.resourceId(), c.operationId());
        };
    }
    private <T> T command(WorkflowTransactionService.Claim c, Class<T> type) {
        T value = codec.read(c.requestJson(), type);
        var tree = codec.tree(value);
        String id = tree.has("requestId") ? tree.path("requestId").asText() : tree.path("operationId").asText();
        String order = tree.has("orderId") ? tree.path("orderId").asText() : tree.path("orderRef").asText();
        if (!Objects.equals(c.operationId().toString(), id) || !Objects.equals(c.orderId().toString(), order)) throw new IllegalArgumentException("Intent identity mismatch.");
        return value;
    }
    private OperationState map(OperationStatus status) {
        return switch (status) {
            case SUCCEEDED -> OperationState.SUCCEEDED;
            case DECLINED -> OperationState.DECLINED;
            case CANCELLED -> OperationState.CANCELLED;
            case PENDING -> OperationState.PENDING;
            default -> OperationState.UNKNOWN;
        };
    }
}
