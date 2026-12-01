package edu.team.harbor.delivery;

import edu.team.harbor.contracts.*;
import edu.team.harbor.delivery.dto.PolicyUpdate;
import edu.team.harbor.delivery.model.SimulationPolicy;
import edu.team.harbor.delivery.repository.*;
import edu.team.harbor.delivery.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Reuses the existing mutable Clock; no sleeps or probabilistic pass conditions. */
@Tag("challenge")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:delivery-challenge;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.rabbitmq.username=test", "spring.rabbitmq.password=test",
        "harbor.internal-service-token=challenge-test-only", "harbor.messaging.enabled=false",
        "harbor.delivery.scheduling-enabled=false", "harbor.delivery.simulation-control-enabled=true"})
@Import(DeliveryIntegrationTest.TestClockConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DeliveryChallengeTest {
    @Autowired DeliveryService service;
    @Autowired DeliveryTransactions transactions;
    @Autowired SimulationService simulation;
    @Autowired DeliveryPlanRepository plans;
    @Autowired DeliveryControlRepository controls;
    @Autowired DeliveryEventRepository events;
    @Autowired SimulationPolicyRepository policies;
    @Autowired PolicyChangeRepository changes;
    @Autowired PublicationReplayRepository replays;
    @Autowired DeliveryIntegrationTest.MutableClock clock;
    @BeforeEach void reset() {
        replays.deleteAllInBatch(); controls.deleteAllInBatch(); events.deleteAllInBatch(); plans.deleteAllInBatch();
        changes.deleteAllInBatch(); policies.deleteAllInBatch();
        clock.now = java.time.Instant.parse("2026-10-22T00:00:00Z");
        var policy = new SimulationPolicy(); policy.setLossProbability(0); policies.saveAndFlush(policy);
    }
    DeliveryRequest request() { return DeliveryIntegrationTest.request(); }
    DeliveryControlCommand command(DeliveryRequest request, List<String> refs) { return new DeliveryControlCommand(UUID.randomUUID(), request.getOrderId(), "CHALLENGE", refs); }
    void ready(DeliveryRequest request) {
        assertEquals(OperationStatus.SUCCEEDED, service.control(request.getRequestId(), "INVENTORY_READY",
                command(request, request.getPickups().stream().map(PickupAllocation::getReservationRef).toList())).getStatus());
    }
    void advance(DeliveryRequest request) { clock.now = clock.now.plusSeconds(10); transactions.advance(request.getRequestId()); }
    PolicyUpdate policy(long delay, double loss, Map<DeliveryStage, Double> overrides, DeliveryStage forced) {
        return new PolicyUpdate(UUID.randomUUID(), simulation.current().revision(), "challenge", "Boundary case", delay, loss, overrides, forced);
    }

    @ParameterizedTest @ValueSource(longs = {1, 10, 5000, 3600000})
    void t04NewPolicyDoesNotRewriteExistingPlan(long delay) {
        var old = request(); service.accept(old.getRequestId(), old); var before = plans.findById(old.getRequestId()).orElseThrow();
        simulation.update(policy(delay, 1, Map.of(), null));
        var next = request(); service.accept(next.getRequestId(), next);
        var preserved = plans.findById(old.getRequestId()).orElseThrow(); var changed = plans.findById(next.getRequestId()).orElseThrow();
        assertEquals(before.getStageDelayMs(), preserved.getStageDelayMs()); assertEquals(before.getPolicyRevision(), preserved.getPolicyRevision());
        assertEquals(before.getLossAtSequence(), preserved.getLossAtSequence()); assertEquals(delay, changed.getStageDelayMs());
        assertTrue(changed.getPolicyRevision() > preserved.getPolicyRevision());
    }

    @ParameterizedTest @ValueSource(longs = {0, -1, 3600001})
    void t03InvalidDelaysDoNotPartiallyChangePolicy(long delay) {
        var before = simulation.current(); assertThrows(RuntimeException.class, () -> simulation.update(policy(delay, 0, Map.of(), null)));
        assertEquals(before, simulation.current()); assertEquals(0, changes.count());
    }

    @ParameterizedTest @ValueSource(doubles = {-0.01, 1.01, Double.NaN, Double.POSITIVE_INFINITY})
    void t03InvalidProbabilitiesLeavePolicyAndAuditUnchanged(double probability) {
        var before = simulation.current(); assertThrows(RuntimeException.class, () -> simulation.update(policy(5000, probability, Map.of(), null)));
        assertEquals(before, simulation.current()); assertEquals(0, changes.count());
    }

    @ParameterizedTest @EnumSource(value = DeliveryStage.class, names = {"REQUEST_RECEIVED", "PICKED_UP", "IN_TRANSIT", "DELIVERED"})
    void t12AProbabilityOneOverrideCannotBeIgnored(DeliveryStage checkpoint) {
        simulation.update(policy(5000, 0, Map.of(checkpoint, 1.0), null));
        var request = request(); service.accept(request.getRequestId(), request); ready(request);
        for (int i = 0; i < 5; i++) advance(request);
        var history = transactions.history(request.getRequestId(), 0);
        assertEquals(DeliveryStage.LOST, history.get(history.size() - 1).getStage());
        assertTrue(history.stream().noneMatch(event -> event.getStage() == DeliveryStage.DELIVERED));
        assertNull(plans.findById(request.getRequestId()).orElseThrow().getNextStageAt());
    }

    @Test void d09AbortTombstoneCannotBeBypassedWithANewAcceptanceBody() {
        var request = request(); service.control(request.getRequestId(), "ABORT_IF_UNACCEPTED", command(request, List.of()));
        request.setRecipientEmail("changed@example.test");
        assertEquals(OperationStatus.DECLINED, service.accept(request.getRequestId(), request).getStatus());
        assertEquals(0, events.count()); assertTrue(plans.findById(request.getRequestId()).orElseThrow().isFenced());
    }

    @Test void d11SuccessfulStopFencesAllFurtherAdvancesAndReadyCommands() {
        var request = request(); service.accept(request.getRequestId(), request); ready(request); advance(request);
        assertEquals(OperationStatus.SUCCEEDED, service.control(request.getRequestId(), "SYSTEM_STOP", command(request, List.of())).getStatus());
        long count = events.count(); for (int i = 0; i < 4; i++) advance(request);
        assertEquals(count, events.count());
        assertEquals(OperationStatus.DECLINED, service.control(request.getRequestId(), "INVENTORY_READY",
                command(request, request.getPickups().stream().map(PickupAllocation::getReservationRef).toList())).getStatus());
    }

    @Test void t07DeliveredCannotBeRewrittenByASystemStop() {
        var request = request(); service.accept(request.getRequestId(), request); ready(request);
        for (int i = 0; i < 3; i++) advance(request);
        var result = service.control(request.getRequestId(), "SYSTEM_STOP", command(request, List.of()));
        assertEquals(OperationStatus.DECLINED, result.getStatus()); assertEquals("ALREADY_DELIVERED", result.getReasonCode());
        assertEquals(DeliveryStage.DELIVERED, transactions.query(request.getRequestId()).getStage()); assertEquals(4, events.count());
    }

    @Test void d12DuplicateOrMissingReadyReferencesCannotAuthorizePickup() {
        var request = request(); service.accept(request.getRequestId(), request);
        var ref = request.getPickups().get(0).getReservationRef();
        assertEquals(OperationStatus.DECLINED, service.control(request.getRequestId(), "INVENTORY_READY", command(request, List.of(ref, ref))).getStatus());
        for (int i = 0; i < 4; i++) advance(request);
        assertEquals(DeliveryStage.REQUEST_RECEIVED, transactions.query(request.getRequestId()).getStage()); assertEquals(1, events.count());
    }
}
