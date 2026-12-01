package edu.team.harbor.email.maintenance.service;
import edu.team.harbor.email.config.*;
import edu.team.harbor.email.maintenance.model.EmailMaintenanceAction;
import edu.team.harbor.email.maintenance.repository.EmailMaintenanceActionRepository;
import edu.team.harbor.email.notification.model.EmailState;
import edu.team.harbor.email.notification.repository.EmailNotificationRepository;
import edu.team.harbor.email.messaging.model.*;
import edu.team.harbor.email.messaging.repository.*;
import edu.team.harbor.email.messaging.service.OutboxTransactionService;
import edu.team.harbor.contracts.MessageTypes;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
public class EmailMaintenanceTransactions {
    public enum Action { RETRY_NOTIFICATION, REPLAY_OUTBOX, REPLAY_FAILURE }
    public record Request(UUID requestId,Action action,UUID resourceId,long expectedVersion,String actor,String reason) { }
    private final EmailMaintenanceActionRepository audits;
    private final EmailNotificationRepository notifications;
    private final OutboxMessageRepository outbox;
    private final MessageFailureRepository failures;
    private final OutboxTransactionService outboxService;
    private final PayloadCodec codec;
    private final MessagingConfig topology;
    public EmailMaintenanceTransactions(EmailMaintenanceActionRepository audits,EmailNotificationRepository notifications,OutboxMessageRepository outbox,MessageFailureRepository failures,OutboxTransactionService outboxService,PayloadCodec codec,MessagingConfig topology) {
        this.audits=audits;this.notifications=notifications;this.outbox=outbox;this.failures=failures;this.outboxService=outboxService;this.codec=codec;this.topology=topology;
    }
    @Transactional
    public UUID execute(Request request) {
        if(request==null || request.requestId()==null || request.action()==null || request.resourceId()==null || request.expectedVersion()<0
                || request.actor()==null || !request.actor().matches("[A-Za-z0-9._@ -]{1,100}") || request.reason()==null || request.reason().isBlank()
                || request.reason().length()>200 || request.reason().chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Invalid maintenance request.");
        String fingerprint=codec.fingerprint(request);var old=previous(request,fingerprint);if(old.isPresent())return old.get();
        String before,after;
        switch(request.action()) {
            case RETRY_NOTIFICATION -> {
                var row=notifications.lock(request.resourceId()).orElseThrow();old=previous(request,fingerprint);if(old.isPresent())return old.get();
                if(row.getVersion()!=request.expectedVersion() || row.getState()!=EmailState.MANUAL_REVIEW)throw new IllegalStateException("Notification is not eligible at this version.");
                before=row.getState().name();after=EmailState.READY.name();row.setState(EmailState.READY);row.setAttempts(0);row.setNextAttemptAt(Instant.now());row.setLastErrorCode(null);row.setLeaseToken(null);row.setLeaseUntil(null);
            }
            case REPLAY_OUTBOX -> {
                var row=outbox.lock(request.resourceId()).orElseThrow();old=previous(request,fingerprint);if(old.isPresent())return old.get();
                if(row.getVersion()!=request.expectedVersion() || row.getState()!=OutboxState.MANUAL_REVIEW)throw new IllegalStateException("Outbox is not eligible at this version.");
                before=row.getState().name();after=OutboxState.READY.name();outboxService.replay(row.getId());
            }
            case REPLAY_FAILURE -> {
                var row=failures.lock(request.resourceId()).orElseThrow();old=previous(request,fingerprint);if(old.isPresent())return old.get();
                if(row.getVersion()!=request.expectedVersion() || row.getState()!=FailureState.DEAD_LETTER || "MESSAGE_TOO_LARGE".equals(row.getLastErrorCode()))throw new IllegalStateException("Failure is not eligible; oversized originals stay in broker DLQ.");
                before=row.getState().name();after=FailureState.REPLAY_QUEUED.name();row.setReplayGeneration(row.getReplayGeneration()+1);row.setAttempts(0);row.setState(FailureState.REPLAY_QUEUED);
                outboxService.enqueue("replay:"+row.getId()+":"+row.getReplayGeneration(),row.getMessageId(),topology.getEventsExchange(),MessageTypes.NOTIFICATION_SEND,Base64.getDecoder().decode(row.getBodyBase64()),row.getCorrelationId(),0);
            }
            default -> throw new IllegalArgumentException("Unsupported action.");
        }
        var audit=new EmailMaintenanceAction();audit.setRequestId(request.requestId());audit.setResourceId(request.resourceId());audit.setAction(request.action().name());audit.setActor(request.actor());audit.setReason(request.reason());audit.setFingerprint(fingerprint);audit.setPreviousState(before);audit.setNextState(after);
        return audits.saveAndFlush(audit).getId();
    }
    private Optional<UUID> previous(Request request,String fingerprint) {
        return audits.findByRequestId(request.requestId()).map(row->{if(!row.getFingerprint().equals(fingerprint))throw new IllegalStateException("Maintenance request ID conflicts.");return row.getId();});
    }
}
