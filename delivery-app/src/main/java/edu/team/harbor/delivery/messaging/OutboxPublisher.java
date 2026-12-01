package edu.team.harbor.delivery.messaging;

import edu.team.harbor.delivery.repository.DeliveryEventRepository;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.Clock;

@Component
@ConditionalOnProperty(name = "harbor.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private final DeliveryEventRepository events;
    private final OutboxTransactions transactions;
    private final ConfirmedPublisher publisher;
    private final Clock clock;

    public OutboxPublisher(DeliveryEventRepository events, OutboxTransactions transactions, ConfirmedPublisher publisher, Clock clock) {
        this.events = events;
        this.transactions = transactions;
        this.publisher = publisher;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${harbor.delivery.publish-delay-ms:500}")
    public void tick() {
        for (var id : events.findPublishable(clock.instant(), PageRequest.of(0, 20))) {
            try {
                var claim = transactions.claim(id);
                if (claim != null) {
                    boolean confirmed = publisher.publish(claim);
                    transactions.complete(claim, confirmed);
                    log.info("eventType=DELIVERY_PUBLICATION messageId={} correlationId={} confirmed={}", id, claim.correlationId(), confirmed);
                }
            } catch (RuntimeException exception) {
                log.error("eventType=DELIVERY_PUBLICATION_FAILED messageId={} cause={}", id, exception.getClass().getSimpleName());
            }
        }
    }
}
