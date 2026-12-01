package edu.team.harbor.delivery.messaging;

import edu.team.harbor.delivery.repository.DeliveryEventRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.UUID;

@Service
public class OutboxTransactions {
    private final DeliveryEventRepository events;
    private final Clock clock;
    private final int maxAttempts;

    public OutboxTransactions(DeliveryEventRepository events, Clock clock,
            @Value("${harbor.delivery.publisher-max-attempts:8}") int maxAttempts) {
        if (maxAttempts < 1 || maxAttempts > 100) throw new IllegalArgumentException("Invalid publication retry budget.");
        this.events = events;
        this.clock = clock;
        this.maxAttempts = maxAttempts;
    }

    @Transactional
    public Claim claim(UUID id) {
        var row = events.lockById(id).orElseThrow();
        Instant now = clock.instant();
        if ("PUBLISHED".equals(row.getPublicationState()) || "ATTENTION".equals(row.getPublicationState())
                || ("SENDING".equals(row.getPublicationState()) && row.getLeaseUntil().isAfter(now))
                || ("PENDING".equals(row.getPublicationState()) && row.getNextAttemptAt().isAfter(now))) return null;
        if (row.getAttempts() >= maxAttempts) {
            row.setPublicationState("ATTENTION");
            row.setLeaseToken(null);
            row.setLeaseUntil(null);
            return null;
        }
        row.setPublicationState("SENDING");
        row.setAttempts(row.getAttempts() + 1);
        row.setLeaseToken(UUID.randomUUID());
        row.setLeaseUntil(now.plusSeconds(15));
        return new Claim(id, row.getLeaseToken(), row.getOrderId().toString(), row.getEnvelopeJson());
    }

    @Transactional
    public void complete(Claim claim, boolean confirmed) {
        var row = events.lockById(claim.eventId()).orElseThrow();
        if (!claim.leaseToken().equals(row.getLeaseToken()) || !"SENDING".equals(row.getPublicationState())) return;
        row.setLeaseToken(null);
        row.setLeaseUntil(null);
        row.setPublicationState(confirmed ? "PUBLISHED" : row.getAttempts() >= maxAttempts ? "ATTENTION" : "PENDING");
        if (confirmed) row.setPublishedAt(clock.instant());
        else row.setNextAttemptAt(clock.instant().plusSeconds(Math.min(60, 1L << Math.min(6, row.getAttempts()))));
    }

    public record Claim(UUID eventId, UUID leaseToken, String correlationId, String envelopeJson) {
    }
}
