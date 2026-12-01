package edu.team.harbor.email.notification.service;
import org.slf4j.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// Reuses tutorial-7's producer scheduling/logging skeleton; no SMTP or random messages.
@Component
public class SimulatedEmailSender {
    private static final Logger log = LoggerFactory.getLogger(SimulatedEmailSender.class);
    public void send(EmailSendTransactions.Claim claim) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Email logging must be outside the DB transaction.");
        log.info("eventType=EMAIL_SIMULATED_SENT notificationId={} orderId={} type={} recipient={} subject={}",
                claim.notificationId(), claim.orderId(), claim.type(), safe(claim.recipient(),254), safe(claim.subject(),200));
    }
    public static String safe(String value, int limit) {
        if (value == null) return "";
        var cleaned = new StringBuilder();
        value.codePoints().limit(limit).forEach(point -> {
            int type = Character.getType(point);
            cleaned.appendCodePoint(Character.isISOControl(point) || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR ? ' ' : point);
        });
        return cleaned.toString();
    }
}
