package edu.team.harbor.email.notification.service;
import edu.team.harbor.email.config.InfrastructureProperties;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import static edu.team.harbor.email.notification.service.EmailFaultInjector.Stage.*;

@Component
@ConditionalOnProperty(name="harbor.email.sending-enabled",havingValue="true",matchIfMissing=true)
public class EmailSendWorker {
    private static final Logger log=LoggerFactory.getLogger(EmailSendWorker.class);
    private final EmailSendTransactions transactions;
    private final SimulatedEmailSender sender;
    private final InfrastructureProperties policy;
    private final EmailFaultInjector faults;
    public EmailSendWorker(EmailSendTransactions transactions,SimulatedEmailSender sender,InfrastructureProperties policy,EmailFaultInjector faults) {
        this.transactions=transactions;this.sender=sender;this.policy=policy;this.faults=faults;
    }
    @Scheduled(fixedDelayString="${harbor.email.send.poll-delay-ms:1000}")
    public void poll() {
        for(int i=0;i<policy.getBatchSize();i++) {
            var next=transactions.claimNext();if(next.isEmpty())return;var claim=next.get();
            boolean logged=false;
            try {faults.hit(BEFORE_SEND,claim.notificationId());sender.send(claim);faults.hit(AFTER_LOG,claim.notificationId());logged=true;}
            catch(RuntimeException exception){log.warn("eventType=EMAIL_SEND_ATTEMPT_FAILED notificationId={} reason=SIMULATED_SEND_FAILED",claim.notificationId());}
            boolean applied=transactions.complete(claim,logged);
            if(logged && applied)faults.hit(AFTER_SENT_COMMIT,claim.notificationId());
        }
    }
}
