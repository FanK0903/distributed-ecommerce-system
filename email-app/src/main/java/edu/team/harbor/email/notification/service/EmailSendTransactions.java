package edu.team.harbor.email.notification.service;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.*;
import edu.team.harbor.email.notification.model.*;
import edu.team.harbor.email.notification.repository.EmailNotificationRepository;
import edu.team.harbor.email.messaging.service.OutboxTransactionService;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Service
public class EmailSendTransactions {
    private final EmailNotificationRepository notifications;
    private final OutboxTransactionService outbox;
    private final EmailSendProperties policy;
    private final MessagingConfig topology;
    private final PayloadCodec codec;
    public EmailSendTransactions(EmailNotificationRepository notifications, OutboxTransactionService outbox, EmailSendProperties policy, MessagingConfig topology, PayloadCodec codec) {
        this.notifications=notifications; this.outbox=outbox; this.policy=policy; this.topology=topology; this.codec=codec;
    }
    @Transactional
    public Optional<Claim> claimNext() {
        var now=Instant.now(); var due=notifications.due(now,PageRequest.of(0,1));
        if(due.isEmpty()) return Optional.empty();
        var row=notifications.lock(due.get(0)).orElseThrow();
        boolean expired=row.getState()==EmailState.PROCESSING && row.getLeaseUntil()!=null && !row.getLeaseUntil().isAfter(now);
        boolean ready=(row.getState()==EmailState.READY || row.getState()==EmailState.RETRY_WAIT) && !row.getNextAttemptAt().isAfter(now);
        if(!expired && !ready) return Optional.empty();
        if(row.getAttempts()>=policy.getMaxAttempts()) { review(row,"SEND_LEASE_RECOVERY_LIMIT"); return Optional.empty(); }
        row.setState(EmailState.PROCESSING);row.setAttempts(row.getAttempts()+1);row.setLeaseToken(UUID.randomUUID());row.setLeaseUntil(now.plus(policy.getLeaseDuration()));
        return Optional.of(new Claim(row.getId(),row.getNotificationId(),row.getOrderId(),row.getType(),row.getRecipient(),row.getSubject(),row.getBody(),row.getLeaseToken()));
    }
    @Transactional
    public boolean complete(Claim claim, boolean logged) {
        var row=notifications.lock(claim.id()).orElseThrow();
        if(row.getState()!=EmailState.PROCESSING || !Objects.equals(row.getLeaseToken(),claim.leaseToken()))return false;
        if(logged) {row.setSentAt(Instant.now());row.setState(EmailState.SENT);row.setLastErrorCode(null);result(row,NotificationStatus.SENT,null);}
        else if(row.getAttempts()>=policy.getMaxAttempts()) review(row,"SEND_ATTEMPTS_EXHAUSTED");
        else {row.setState(EmailState.RETRY_WAIT);row.setLastErrorCode("SIMULATED_SEND_FAILED");row.setNextAttemptAt(Instant.now().plus(policy.backoff(row.getAttempts())));}
        row.setLeaseToken(null);row.setLeaseUntil(null);return true;
    }
    private void review(EmailNotification row,String reason) {
        row.setState(EmailState.MANUAL_REVIEW);row.setLastErrorCode(reason);row.setLeaseToken(null);row.setLeaseUntil(null);
        result(row,NotificationStatus.DEAD_LETTER,reason);
    }
    private void result(EmailNotification row,NotificationStatus status,String reason) {
        String key="email-result:"+row.getNotificationId()+":"+status;
        UUID messageId=UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        var result=new NotificationResult(row.getNotificationId(),row.getBusinessKey(),status,row.getSentAt(),reason);
        codec.validate(result);
        var envelope=new MessageEnvelope<>(messageId,MessageTypes.NOTIFICATION_RESULT,1,"harbor-email",row.getOrderId().toString(),row.getCommandMessageId(),Instant.now(),result);
        // A result status is immutable. Review can happen again after an audited retry.
        if(!outbox.hasBusinessKey(key)) outbox.enqueue(key,messageId,topology.getEventsExchange(),MessageTypes.NOTIFICATION_RESULT,
                codec.json(envelope).getBytes(StandardCharsets.UTF_8),row.getOrderId().toString(),0);
    }
    public record Claim(UUID id,UUID notificationId,UUID orderId,NotificationType type,String recipient,String subject,String body,UUID leaseToken) { }
}
