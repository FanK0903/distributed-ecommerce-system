package edu.team.harbor.email.messaging.service;

import edu.team.harbor.email.config.InfrastructureProperties;
import edu.team.harbor.email.messaging.model.*;
import edu.team.harbor.email.messaging.repository.OutboxMessageRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
public class OutboxTransactionService {
    private final OutboxMessageRepository outbox;
    private final InfrastructureProperties policy;
    public OutboxTransactionService(OutboxMessageRepository outbox, InfrastructureProperties policy) { this.outbox = outbox; this.policy = policy; }

    @Transactional(readOnly=true)
    public boolean hasBusinessKey(String key) { return outbox.findByBusinessKey(key).isPresent(); }
    @Transactional
    public UUID enqueue(String businessKey, UUID messageId, String exchange, String routingKey, byte[] body, String correlationId, int retryAttempt) {
        var previous = outbox.findByBusinessKey(businessKey);
        String encoded = Base64.getEncoder().encodeToString(body);
        if (previous.isPresent()) {
            var old = previous.get();
            if (!old.getMessageId().equals(messageId) || !old.getBodyBase64().equals(encoded) || !old.getExchangeName().equals(exchange)
                    || !old.getRoutingKey().equals(routingKey) || !old.getCorrelationId().equals(correlationId)
                    || old.getRetryAttempt() != retryAttempt) throw new IllegalArgumentException("Outbox business key conflicts.");
            return old.getId();
        }
        var row = new OutboxMessage(); row.setBusinessKey(businessKey); row.setMessageId(messageId); row.setExchangeName(exchange);
        row.setRoutingKey(routingKey); row.setBodyBase64(encoded); row.setCorrelationId(correlationId); row.setRetryAttempt(retryAttempt);
        row.setState(OutboxState.READY); row.setNextAttemptAt(Instant.now()); outbox.saveAndFlush(row);
        return row.getId();
    }
    @Transactional
    public Optional<Claim> claimNext() {
        var now = Instant.now(); var due = outbox.due(now, PageRequest.of(0, 1));
        if (due.isEmpty()) return Optional.empty();
        var row = outbox.lock(due.get(0)).orElseThrow();
        if (row.getState() == OutboxState.IN_FLIGHT && row.getLeaseUntil().isAfter(now)) return Optional.empty();
        if (row.getState() != OutboxState.IN_FLIGHT && (row.getState() != OutboxState.READY || row.getNextAttemptAt().isAfter(now))) return Optional.empty();
        if (row.getAttempts() >= policy.getMaxAttempts()) {
            row.setState(OutboxState.MANUAL_REVIEW); row.setLastErrorCode("LEASE_RECOVERY_LIMIT");
            row.setLeaseToken(null); row.setLeaseUntil(null); return Optional.empty();
        }
        row.setState(OutboxState.IN_FLIGHT); row.setAttempts(row.getAttempts() + 1); row.setLeaseToken(UUID.randomUUID()); row.setLeaseUntil(now.plus(policy.getLeaseDuration()));
        return Optional.of(new Claim(row.getId(), row.getMessageId(), row.getExchangeName(), row.getRoutingKey(), row.getBodyBase64(), row.getCorrelationId(), row.getRetryAttempt(), row.getLeaseToken()));
    }
    @Transactional
    public boolean complete(Claim claim, boolean published, String reason) {
        var row = outbox.lock(claim.id()).orElseThrow();
        if (!Objects.equals(row.getLeaseToken(), claim.leaseToken()) || row.getState() != OutboxState.IN_FLIGHT) return false;
        if (published) { row.setState(OutboxState.PUBLISHED); row.setPublishedAt(Instant.now()); row.setLastErrorCode(null); }
        else { row.setState(row.getAttempts() >= policy.getMaxAttempts() ? OutboxState.MANUAL_REVIEW : OutboxState.READY);
            row.setLastErrorCode(reason); row.setNextAttemptAt(Instant.now().plus(policy.backoff(row.getAttempts()))); }
        row.setLeaseToken(null); row.setLeaseUntil(null); return true;
    }
    @Transactional
    public void replay(UUID id) {
        var row = outbox.lock(id).orElseThrow();
        if (row.getState() != OutboxState.MANUAL_REVIEW) throw new IllegalStateException("Only unresolved outbox records can be replayed.");
        row.setState(OutboxState.READY); row.setAttempts(0); row.setNextAttemptAt(Instant.now()); row.setLastErrorCode(null);
    }
    public record Claim(UUID id, UUID messageId, String exchange, String routingKey, String bodyBase64, String correlationId, int retryAttempt, UUID leaseToken) { }
}
