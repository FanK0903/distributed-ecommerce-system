package edu.team.harbor.store.admin.service;

import edu.team.harbor.store.admin.dto.*;
import edu.team.harbor.store.order.service.OrderMutationGate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
@PreAuthorize("hasRole('ADMIN')")
public class AdminActionService {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(AdminActionService.class);
    private final OrderMutationGate gate;
    private final AdminActionTransactions transactions;
    public AdminActionService(OrderMutationGate gate,AdminActionTransactions transactions){this.gate=gate;this.transactions=transactions;}
    public DiagnosticsDTO.Audit perform(String action,UUID resource,AdminActionRequest request){
        var receipt=gate.run(()->transactions.perform(action,resource,request));
        log.info("eventType=ADMIN_ACTION requestId={} actorId={} resourceId={} action={} result=QUEUED",receipt.requestId(),receipt.actorId(),receipt.resourceId(),receipt.action());
        return receipt;
    }
}
