package edu.team.harbor.email.notification.service;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import edu.team.harbor.email.config.PayloadFingerprint;

@Service
public class NotificationAcceptanceService {
    private final NotificationDecoder decoder;
    private final NotificationTransactions transactions;
    public NotificationAcceptanceService(NotificationDecoder decoder, NotificationTransactions transactions) {
        this.decoder = decoder; this.transactions = transactions;
    }
    public void process(String consumer, byte[] body, String messageId) {
        var envelope = decoder.decode(body, messageId);
        for (int attempt = 0; ; attempt++) {
            try { transactions.accept(consumer, envelope, PayloadFingerprint.source(body, messageId)); return; }
            catch (DataIntegrityViolationException conflict) {
                // A concurrent unique-key winner is compared in a fresh transaction.
                if (attempt >= 2) throw conflict;
            }
        }
    }
}
