package edu.team.harbor.email.notification.service;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.PayloadCodec;
import edu.team.harbor.email.messaging.model.InboxMessage;
import edu.team.harbor.email.messaging.repository.InboxMessageRepository;
import edu.team.harbor.email.messaging.repository.MessageFailureRepository;
import edu.team.harbor.email.messaging.model.FailureState;
import edu.team.harbor.email.messaging.service.MessageRejectedException;
import edu.team.harbor.email.notification.model.*;
import edu.team.harbor.email.notification.repository.EmailNotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;

// Adapted from tutorial-7 TradeDataService: DTO mapping and persistence in one transaction.
@Service
public class NotificationTransactions {
    private final EmailNotificationRepository notifications;
    private final InboxMessageRepository inbox;
    private final PayloadCodec codec;
    private final MessageFailureRepository failures;
    public NotificationTransactions(EmailNotificationRepository notifications, InboxMessageRepository inbox, PayloadCodec codec, MessageFailureRepository failures) {
        this.notifications = notifications; this.inbox = inbox; this.codec = codec; this.failures = failures;
    }
    @Transactional
    public void accept(String consumer, MessageEnvelope<NotificationCommand> envelope, String sourceFingerprint) {
        var command = envelope.getPayload();
        String envelopeFingerprint = codec.fingerprint(envelope), fingerprint = codec.fingerprint(command);
        var previousMessage = inbox.findByConsumerNameAndMessageId(consumer, envelope.getMessageId());
        if (previousMessage.isPresent()) {
            if (!previousMessage.get().getFingerprint().equals(envelopeFingerprint)) throw conflict("MESSAGE_ID_CONFLICT");
            recovered(consumer, sourceFingerprint);
            return;
        }
        var previous = notifications.findByNotificationId(command.getNotificationId());
        var keyOwner = notifications.findByBusinessKey(command.getBusinessKey());
        if (previous.isPresent() || keyOwner.isPresent()) {
            if (previous.isEmpty() || keyOwner.isEmpty() || !previous.get().getId().equals(keyOwner.get().getId())
                    || !previous.get().getCommandFingerprint().equals(fingerprint)) throw conflict("NOTIFICATION_IDENTITY_CONFLICT");
        } else {
            var row = new EmailNotification(); row.setNotificationId(command.getNotificationId()); row.setBusinessKey(command.getBusinessKey());
            row.setOrderId(command.getOrderId()); row.setCommandMessageId(envelope.getMessageId()); row.setRecipient(command.getRecipient());
            row.setType(command.getType()); row.setCommandJson(codec.json(command)); row.setCommandFingerprint(fingerprint);
            row.setSubject(command.getTemplateData().get("subject")); row.setBody(command.getTemplateData().get("body"));
            row.setState(EmailState.READY); row.setNextAttemptAt(Instant.now()); notifications.saveAndFlush(row);
        }
        var accepted = new InboxMessage(); accepted.setConsumerName(consumer); accepted.setMessageId(envelope.getMessageId());
        accepted.setNotificationId(command.getNotificationId()); accepted.setFingerprint(envelopeFingerprint); accepted.setProcessedAt(Instant.now());
        inbox.saveAndFlush(accepted);
        recovered(consumer, sourceFingerprint);
    }
    private void recovered(String consumer, String sourceFingerprint) {
        failures.findByConsumerNameAndSourceFingerprint(consumer, sourceFingerprint).ifPresent(row -> {
            row.setState(FailureState.RECOVERED); row.setLastErrorCode("RECOVERED");
        });
    }
    private MessageRejectedException conflict(String code) { return new MessageRejectedException(code, true); }
}
