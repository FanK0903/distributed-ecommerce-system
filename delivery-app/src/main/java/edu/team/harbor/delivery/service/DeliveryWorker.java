package edu.team.harbor.delivery.service;

import edu.team.harbor.delivery.repository.DeliveryPlanRepository;
import org.slf4j.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.Clock;

@Component
public class DeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);
    private final DeliveryPlanRepository plans;
    private final DeliveryTransactions transactions;
    private final Clock clock;

    public DeliveryWorker(DeliveryPlanRepository plans, DeliveryTransactions transactions, Clock clock) {
        this.plans = plans;
        this.transactions = transactions;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${harbor.delivery.poll-delay-ms:250}")
    public void tick() {
        for (var id : plans.findDue(clock.instant(), PageRequest.of(0, 20))) {
            try { transactions.advance(id); }
            catch (RuntimeException exception) {
                log.error("eventType=DELIVERY_ADVANCE_FAILED requestId={} cause={}", id, exception.getClass().getSimpleName());
            }
        }
    }
}
