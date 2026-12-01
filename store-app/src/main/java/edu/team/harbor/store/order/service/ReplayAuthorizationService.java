package edu.team.harbor.store.order.service;

import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Objects;

@Service
public class ReplayAuthorizationService {
    private final StoreOrderRepository orders;
    private final ExternalOperationRepository operations;
    private final NormalOperationGuard guard;
    public ReplayAuthorizationService(StoreOrderRepository orders, ExternalOperationRepository operations, NormalOperationGuard guard) {
        this.orders=orders; this.operations=operations; this.guard=guard;
    }
    @Transactional
    public boolean allowed(WorkflowTransactionService.Claim claim) {
        var order=orders.findByIdForUpdate(claim.orderId()).orElseThrow();var operation=operations.lock(claim.operationId()).orElseThrow();
        if (operation.getState()!=OperationState.IN_FLIGHT || !Objects.equals(operation.getLeaseToken(),claim.leaseToken())
                || !(operation.getBusinessKey().startsWith("normal:") || operation.getBusinessKey().startsWith("compensation:"))) return false;
        // Query first; only the original immutable, provider-idempotent command can be replayed.
        try {guard.beforeSend(order,operation);return true;} catch (IllegalStateException exception) {return false;}
    }
}
