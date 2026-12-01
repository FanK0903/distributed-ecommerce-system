package edu.team.harbor.store.order.service;

import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="harbor.workflow.enabled",havingValue="true",matchIfMissing=true)
public class RecoveryPoller {
    private static final Logger log=LoggerFactory.getLogger(RecoveryPoller.class);
    private final RecoveryService service;
    public RecoveryPoller(RecoveryService service) { this.service=service; }
    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(fixedDelayString="${harbor.recovery.poll-delay-ms:60000}")
    public void scan() {
        try { service.scan(); }
        catch (RuntimeException exception) { log.warn("eventType=RECOVERY_WAIT failureType={}",exception.getClass().getSimpleName()); }
    }
}
