package edu.team.harbor.delivery;

import edu.team.harbor.delivery.dto.PolicyUpdate;
import edu.team.harbor.delivery.repository.*;
import edu.team.harbor.delivery.model.SimulationPolicy;
import edu.team.harbor.delivery.service.*;
import edu.team.harbor.delivery.messaging.OutboxTransactions;
import edu.team.harbor.contracts.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import java.nio.file.Path;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class DeliveryRestartTest {
    @TempDir Path directory;

    @Test
    void restartRetainsRequestControlHistoryDueTimeAndPendingEnvelope() {
        String url = "jdbc:h2:file:" + directory.resolve("delivery").toAbsolutePath().toString().replace('\\', '/') + ";MODE=PostgreSQL";
        var request = DeliveryIntegrationTest.request();
        UUID readyId = UUID.randomUUID();
        String envelope;
        try (var first = start(url, "create")) {
            var policy = new SimulationPolicy();
            policy.setLossProbability(0);
            first.getBean(SimulationPolicyRepository.class).saveAndFlush(policy);
            first.getBean(SimulationService.class).update(new PolicyUpdate(UUID.randomUUID(), 0, "tester", "restart", 1, 0, Map.of(), null));
            first.getBean(DeliveryService.class).accept(request.getRequestId(), request);
            var command = new DeliveryControlCommand(readyId, request.getOrderId(), "TEST", List.of("a", "b"));
            first.getBean(DeliveryService.class).control(request.getRequestId(), "INVENTORY_READY", command);
            envelope = first.getBean(DeliveryEventRepository.class).findAll().get(0).getEnvelopeJson();
        }
        try (var second = start(url, "validate")) {
            var transactions = second.getBean(DeliveryTransactions.class);
            assertThat(transactions.queryControl(request.getRequestId(), readyId).getControl().isInventoryReady()).isTrue();
            assertThat(second.getBean(DeliveryPlanRepository.class).findById(request.getRequestId()).orElseThrow().getNextStageAt()).isNotNull();
            transactions.advance(request.getRequestId());
            assertThat(transactions.history(request.getRequestId(), 0)).extracting(DeliveryStageChanged::getStage)
                    .containsExactly(DeliveryStage.REQUEST_RECEIVED, DeliveryStage.PICKED_UP);
            var event = second.getBean(DeliveryEventRepository.class).findAll().stream().filter(e -> e.getSequence() == 1).findFirst().orElseThrow();
            var claim = second.getBean(OutboxTransactions.class).claim(event.getEventId());
            assertThat(claim.envelopeJson()).isEqualTo(envelope);
        }
    }

    private ConfigurableApplicationContext start(String url, String ddl) {
        return new SpringApplicationBuilder(DeliveryApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=" + url, "--spring.datasource.driver-class-name=org.h2.Driver",
                "--spring.datasource.username=sa", "--spring.datasource.password=", "--spring.jpa.hibernate.ddl-auto=" + ddl,
                "--spring.rabbitmq.username=test", "--spring.rabbitmq.password=test", "--harbor.internal-service-token=test-token",
                "--harbor.messaging.enabled=false", "--harbor.delivery.scheduling-enabled=false", "--harbor.delivery.simulation-control-enabled=true");
    }
}
