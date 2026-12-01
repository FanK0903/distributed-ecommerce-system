package edu.team.harbor.email.messaging.service;

import edu.team.harbor.email.config.*;
import edu.team.harbor.email.config.MessagingConfig;
import edu.team.harbor.email.messaging.model.*;
import edu.team.harbor.email.messaging.repository.MessageFailureRepository;
import edu.team.harbor.contracts.MessageTypes;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class FailureTransactionService {
    private final MessagingConfig topology;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    private final MessageFailureRepository failures;
    private final OutboxTransactionService outbox;
    private final InfrastructureProperties policy;
    public FailureTransactionService(MessageFailureRepository failures, OutboxTransactionService outbox, InfrastructureProperties policy, com.fasterxml.jackson.databind.ObjectMapper mapper, MessagingConfig topology) {
        this.topology = topology;
        this.mapper = mapper; this.failures = failures; this.outbox = outbox; this.policy = policy;
    }
    @Transactional
    public void record(String consumer, byte[] body, String messageId, String correlationId, int attempt, String code, boolean permanent) {
        String fingerprint = PayloadFingerprint.source(body, messageId);
        var row = failures.findByConsumerNameAndSourceFingerprint(consumer, fingerprint).orElseGet(MessageFailure::new);
        if (row.getId() != null && (row.getState() == FailureState.DEAD_LETTER || row.getState() == FailureState.RECOVERED)) return;
        if (row.getId() == null) {
            row.setConsumerName(consumer); row.setSourceFingerprint(fingerprint); row.setBodyBase64(Base64.getEncoder().encodeToString(Arrays.copyOf(body, Math.min(body.length, 65536))));
            row.setMessageId(safeId(messageId, body, consumer + fingerprint)); row.setCorrelationId(safeCorrelation(correlationId));
        }
        int next = Math.max(attempt + 1, row.getAttempts());
        boolean dead = permanent || next >= policy.getConsumerAttempts();
        row.setAttempts(next); row.setLastErrorCode(code); row.setState(dead ? FailureState.DEAD_LETTER : FailureState.RETRY_QUEUED);
        failures.saveAndFlush(row);
        if (body.length > 65536) return;
        outbox.enqueue("failure:" + row.getId() + ":" + row.getReplayGeneration() + ":" + next, row.getMessageId(),
                dead ? topology.getDeadExchange() : topology.getRetryExchange(),
                consumer, body, row.getCorrelationId(), next);
    }
    private UUID safeId(String id, byte[] body, String fallback) {
        if (id == null) { try { id = mapper.readTree(body).path("messageId").asText(); } catch (Exception ignored) { } }
        try { return UUID.fromString(id); } catch (Exception exception) { return UUID.nameUUIDFromBytes(fallback.getBytes(StandardCharsets.UTF_8)); }
    }
    private String safeCorrelation(String value) { return value != null && value.matches("[A-Za-z0-9._-]{1,64}") ? value : UUID.randomUUID().toString(); }
}
