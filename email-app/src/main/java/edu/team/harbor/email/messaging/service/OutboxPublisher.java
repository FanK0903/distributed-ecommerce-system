package edu.team.harbor.email.messaging.service;

import edu.team.harbor.email.config.*;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "harbor.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private final OutboxTransactionService transactions;
    private final ConfirmedPublisher publisher;
    private final InfrastructureProperties policy;
    private final edu.team.harbor.email.notification.service.EmailFaultInjector faults;
    public OutboxPublisher(OutboxTransactionService transactions, ConfirmedPublisher publisher, InfrastructureProperties policy, edu.team.harbor.email.notification.service.EmailFaultInjector faults) {
        this.faults=faults; this.transactions = transactions; this.publisher = publisher; this.policy = policy;
    }
    @Scheduled(fixedDelayString = "${harbor.messaging.poll-delay-ms:1000}")
    public void poll() {
        for (int i = 0; i < policy.getBatchSize(); i++) {
            var next = transactions.claimNext(); if (next.isEmpty()) return;
            var claim = next.get(); String previous = MDC.get("correlationId");
            try {
                MDC.put("correlationId", claim.correlationId());
                boolean published = publisher.publish(claim);
                if(published) faults.hit(edu.team.harbor.email.notification.service.EmailFaultInjector.Stage.AFTER_PUBLISH, claim.messageId());
                transactions.complete(claim, published, published ? null : "BROKER_NOT_CONFIRMED_OR_UNROUTABLE");
                log.info("eventType=OUTBOX_PUBLISH messageId={} outboxId={} confirmedAndRouted={}", claim.messageId(), claim.id(), published);
            } finally { if (previous == null) MDC.remove("correlationId"); else MDC.put("correlationId", previous); }
        }
    }
}
