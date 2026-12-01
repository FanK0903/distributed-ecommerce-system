package edu.team.harbor.delivery.service;

import edu.team.harbor.delivery.config.PayloadCodec;
import edu.team.harbor.delivery.dto.ReplayCommand;
import edu.team.harbor.delivery.errors.DeliveryException;
import edu.team.harbor.delivery.model.PublicationReplay;
import edu.team.harbor.delivery.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.UUID;

@Service
public class PublicationMaintenance {
    private final DeliveryEventRepository events;
    private final PublicationReplayRepository audits;
    private final PayloadCodec codec;
    private final Clock clock;

    public PublicationMaintenance(DeliveryEventRepository events, PublicationReplayRepository audits, PayloadCodec codec, Clock clock) {
        this.events = events;
        this.audits = audits;
        this.codec = codec;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PublicationView query(UUID eventId) {
        var row = events.findById(eventId).orElseThrow(() -> new DeliveryException("NOT_FOUND"));
        return new PublicationView(eventId, row.getPublicationState(), row.getAttempts(), row.getNextAttemptAt(), row.getPublishedAt());
    }

    @Transactional
    public void replay(UUID eventId, ReplayCommand command) {
        codec.validate(command);
        var row = events.lockById(eventId).orElseThrow(() -> new DeliveryException("NOT_FOUND"));
        String fingerprint = codec.fingerprint(command);
        var previous = audits.findById(command.operationId());
        if (previous.isPresent()) {
            if (!previous.get().getEventId().equals(eventId) || !previous.get().getFingerprint().equals(fingerprint)) {
                throw new DeliveryException("OPERATION_ID_CONFLICT");
            }
            return;
        }
        if (!"ATTENTION".equals(row.getPublicationState())) throw new DeliveryException("EVENT_NOT_REPLAYABLE");
        var audit = new PublicationReplay();
        audit.setOperationId(command.operationId());
        audit.setEventId(eventId);
        audit.setFingerprint(fingerprint);
        audit.setActor(command.actor());
        audit.setReason(command.reason());
        audit.setPreviousAttempts(row.getAttempts());
        audits.saveAndFlush(audit);
        row.setPublicationState("PENDING");
        row.setAttempts(0);
        row.setNextAttemptAt(clock.instant());
        row.setLeaseToken(null);
        row.setLeaseUntil(null);
    }

    public record PublicationView(UUID eventId, String state, int attempts, Instant nextAttemptAt, Instant publishedAt) {
    }
}
