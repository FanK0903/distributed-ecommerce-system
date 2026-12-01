package edu.team.harbor.store.order.service;

import org.slf4j.*;
import org.springframework.stereotype.Service;

@Service
public class CompensationCoordinator {
    private static final Logger log=LoggerFactory.getLogger(CompensationCoordinator.class);
    private final CompensationService transactions;
    public CompensationCoordinator(CompensationService transactions) { this.transactions=transactions; }
    public boolean workOne() {
        var next=transactions.nextDue(); if (next.isEmpty()) return false;
        try { return transactions.workOne(); }
        catch (RuntimeException exception) {
            // The failed transaction has rolled back before its diagnostic is persisted separately.
            transactions.markReview(next.get());
            log.warn("eventType=COMPENSATION_REVIEW orderId={} failureType={}",next.get(),exception.getClass().getSimpleName());
            return true;
        }
    }
}
