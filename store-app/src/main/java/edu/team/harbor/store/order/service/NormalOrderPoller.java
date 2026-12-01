package edu.team.harbor.store.order.service;

import edu.team.harbor.store.config.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "harbor.workflow.enabled", havingValue = "true", matchIfMissing = true)
public class NormalOrderPoller {
    private final NormalOrderCoordinator coordinator;
    private final NormalOrderProperties properties;
    private final InfrastructureProperties policy;
    public NormalOrderPoller(NormalOrderCoordinator coordinator, NormalOrderProperties properties, InfrastructureProperties policy) {
        this.coordinator = coordinator; this.properties = properties; this.policy = policy;
    }
    @Scheduled(fixedDelayString = "${harbor.normal-orders.poll-delay-ms:1000}")
    public void poll() { if (properties.isEnabled()) for (int i = 0; i < policy.getBatchSize(); i++) if (!coordinator.workOne()) return; }
}
