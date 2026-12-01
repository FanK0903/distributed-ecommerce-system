package edu.team.harbor.store.order.service;

import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="harbor.workflow.enabled",havingValue="true",matchIfMissing=true)
public class CompensationPoller {
    private static final Logger log=LoggerFactory.getLogger(CompensationPoller.class);
    private final CompensationCoordinator service;
    public CompensationPoller(CompensationCoordinator service) { this.service=service; }
    @Scheduled(fixedDelayString="${harbor.compensation.poll-delay-ms:1000}")
    public void poll() {
        try { for (int i=0;i<5;i++) if (!service.workOne()) return; }
        catch (RuntimeException exception) { log.warn("eventType=COMPENSATION_WAIT failureType={}",exception.getClass().getSimpleName()); }
    }
}
