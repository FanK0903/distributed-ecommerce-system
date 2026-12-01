package edu.team.harbor.store.messaging.service;

import edu.team.harbor.store.config.*;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.messaging.repository.MessageFailureRepository;
import edu.team.harbor.contracts.MessageTypes;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class FailureTransactionService {
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    private final MessageFailureRepository failures;
    private final OutboxTransactionService outbox;
    private final InfrastructureProperties policy;
    public FailureTransactionService(MessageFailureRepository failures, OutboxTransactionService outbox, InfrastructureProperties policy, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        this.mapper = mapper; this.failures = failures; this.outbox = outbox; this.policy = policy;
    }
    @Transactional
    public void record(String consumer, byte[] body, String messageId, String correlationId, int attempt, String code, boolean permanent) {
        String fingerprint = PayloadFingerprint.sha256(body);
        var row = failures.findByConsumerNameAndSourceFingerprint(consumer, fingerprint).orElseGet(MessageFailure::new);
        if (row.getId() == null) {
            row.setConsumerName(consumer); row.setSourceFingerprint(fingerprint); row.setBodyBase64(Base64.getEncoder().encodeToString(body));
            row.setMessageId(safeId(messageId, body, consumer + fingerprint)); row.setCorrelationId(safeCorrelation(correlationId));
        }
        int next = Math.max(attempt + 1, row.getAttempts());
        boolean dead = permanent || next >= policy.getConsumerAttempts();
        row.setAttempts(next); row.setLastErrorCode(code); row.setState(dead ? FailureState.DEAD_LETTER : FailureState.RETRY_QUEUED);
        failures.saveAndFlush(row);
        outbox.enqueue("failure:" + row.getId() + ":" + row.getReplayGeneration() + ":" + next, row.getMessageId(),
                dead ? MessagingConfig.DEAD_EXCHANGE : MessagingConfig.RETRY_EXCHANGE,
                consumer, body, row.getCorrelationId(), next);
    }
    @Transactional
    public void replay(UUID failureId) {
        var row = failures.lock(failureId).orElseThrow();
        if (row.getState() != FailureState.DEAD_LETTER) throw new IllegalStateException("Only dead messages can be replayed.");
        row.setReplayGeneration(row.getReplayGeneration() + 1); row.setAttempts(0); row.setState(FailureState.REPLAY_QUEUED);
        outbox.enqueue("replay:" + row.getId() + ":" + row.getReplayGeneration(), row.getMessageId(), MessageTypes.EVENTS_EXCHANGE,
                MessagingConfig.routingKey(row.getConsumerName()), Base64.getDecoder().decode(row.getBodyBase64()), row.getCorrelationId(), 0);
    }
    private UUID safeId(String id, byte[] body, String fallback) {
        if (id == null) { try { id = mapper.readTree(body).path("messageId").asText(); } catch (Exception ignored) { } }
        try { return UUID.fromString(id); } catch (Exception exception) { return UUID.nameUUIDFromBytes(fallback.getBytes(StandardCharsets.UTF_8)); }
    }
    private String safeCorrelation(String value) { return value != null && value.matches("[A-Za-z0-9._-]{1,64}") ? value : UUID.randomUUID().toString(); }
}
