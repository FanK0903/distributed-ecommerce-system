package edu.team.harbor.store.order.service;

import edu.team.harbor.store.order.dto.OrderDTO;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
public class CancellationService {
    private final OrderMutationGate gate;
    private final CancellationTransactionService transactions;
    private final OrderQueryService query;
    public CancellationService(OrderMutationGate gate, CancellationTransactionService transactions, OrderQueryService query) {
        this.gate=gate; this.transactions=transactions; this.query=query;
    }
    public OrderDTO request(UUID customer, UUID order) {
        return gate.run(() -> { transactions.request(customer,order); return query.detail(customer,order); });
    }
}
