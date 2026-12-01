package edu.team.harbor.delivery.service;

import edu.team.harbor.contracts.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class DeliveryService {
    private final DeliveryTransactions transactions;

    public DeliveryService(DeliveryTransactions transactions) { this.transactions = transactions; }

    public DeliveryReceipt accept(UUID id, DeliveryRequest request) {
        return retryIdentityRace(() -> transactions.accept(id, request));
    }

    public DeliveryReceipt control(UUID id, String action, DeliveryControlCommand command) {
        return retryIdentityRace(() -> transactions.control(id, action, command));
    }

    private DeliveryReceipt retryIdentityRace(Supplier<DeliveryReceipt> mutation) {
        try { return mutation.get(); }
        catch (DataIntegrityViolationException conflict) {
            // A missing-row insert can race an acceptance/fence; retry after rollback in a fresh transaction.
            return mutation.get();
        }
    }
}
