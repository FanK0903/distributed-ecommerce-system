package edu.team.harbor.store.order.service;

import edu.team.harbor.store.config.*;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "harbor.workflow.enabled", havingValue = "true", matchIfMissing = true)
public class OrderWorkflowService {
    private static final Logger log = LoggerFactory.getLogger(OrderWorkflowService.class);
    private final OrderMutationGate gate;
    private final WorkflowTransactionService transactions;
    private final OperationExecutor executor;
    private final InfrastructureProperties policy;
    public OrderWorkflowService(WorkflowTransactionService transactions, OperationExecutor executor, InfrastructureProperties policy, OrderMutationGate gate) {
        this.gate = gate; this.transactions = transactions; this.executor = executor; this.policy = policy;
    }
    @Scheduled(fixedDelayString = "${harbor.workflow.poll-delay-ms:1000}")
    public void poll() {
        for (int i = 0; i < policy.getBatchSize(); i++) {
            if (!gate.run(this::executeOne)) return;
        }
    }
    private boolean executeOne() {
            var next = transactions.claimNext();
            if (next.isEmpty()) return false;
            var claim = next.get(); String previous = MDC.get(CorrelationIdFilter.ATTRIBUTE);
            try {
                MDC.put(CorrelationIdFilter.ATTRIBUTE, claim.orderId().toString());
                var outcome = executor.execute(claim); boolean applied = transactions.complete(claim, outcome);
                log.info("eventType=EXTERNAL_OPERATION operationId={} orderId={} result={} applied={}", claim.operationId(), claim.orderId(), outcome.state(), applied);
            } finally {
                if (previous == null) MDC.remove(CorrelationIdFilter.ATTRIBUTE); else MDC.put(CorrelationIdFilter.ATTRIBUTE, previous);
            }
        return true;
    }
}
