package edu.team.harbor.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.team.harbor.contracts.*;
import edu.team.harbor.delivery.dto.*;
import edu.team.harbor.delivery.errors.DeliveryException;
import edu.team.harbor.delivery.messaging.OutboxTransactions;
import edu.team.harbor.delivery.model.SimulationPolicy;
import edu.team.harbor.delivery.repository.*;
import edu.team.harbor.delivery.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.test.web.servlet.MockMvc;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:delivery;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.rabbitmq.username=test", "spring.rabbitmq.password=test",
        "harbor.internal-service-token=test-token", "harbor.messaging.enabled=false",
        "harbor.delivery.scheduling-enabled=false", "harbor.delivery.simulation-control-enabled=true"})
@AutoConfigureMockMvc
@Import(DeliveryIntegrationTest.TestClockConfiguration.class)
class DeliveryIntegrationTest {
    @Autowired DeliveryService service;
    @Autowired DeliveryTransactions transactions;
    @Autowired SimulationService simulation;
    @Autowired OutboxTransactions outbox;
    @Autowired PublicationMaintenance maintenance;
    @Autowired DeliveryPlanRepository plans;
    @Autowired DeliveryControlRepository controls;
    @Autowired DeliveryEventRepository events;
    @Autowired SimulationPolicyRepository policies;
    @Autowired PolicyChangeRepository changes;
    @Autowired PublicationReplayRepository replays;
    @Autowired MutableClock clock;
    @Autowired MockMvc http;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void reset() {
        replays.deleteAll();
        controls.deleteAll();
        events.deleteAll();
        plans.deleteAll();
        changes.deleteAll();
        policies.deleteAll();
        clock.now = Instant.parse("2026-10-21T00:00:00Z");
        var policy = new SimulationPolicy();
        policy.setLossProbability(0);
        policies.saveAndFlush(policy);
    }

    @Test
    void fullMultiWarehouseFlowHasContiguousDurableHistory() {
        var request = request();
        var receipt = service.accept(request.getRequestId(), request);
        assertThat(receipt.isPickupArranged()).isTrue();
        assertThat(receipt.getStage()).isEqualTo(DeliveryStage.REQUEST_RECEIVED);
        ready(request);
        advance(request, 3);
        var history = transactions.history(request.getRequestId(), 0);
        assertThat(history).extracting(DeliveryStageChanged::getStage).containsExactly(
                DeliveryStage.REQUEST_RECEIVED, DeliveryStage.PICKED_UP, DeliveryStage.IN_TRANSIT, DeliveryStage.DELIVERED);
        assertThat(history).extracting(DeliveryStageChanged::getSequence).containsExactly(1L, 2L, 3L, 4L);
        assertThat(transactions.history(request.getRequestId(), 2)).hasSize(2);
        assertThat(plans.findById(request.getRequestId()).orElseThrow().getNextStageAt()).isNull();
        for (var event : events.findAll()) {
            assertThat(event.getEnvelopeJson()).contains("harbor-delivery", MessageTypes.DELIVERY_STAGE_CHANGED,
                    request.getOrderId().toString(), event.getEventId().toString());
        }
    }

    @Test
    void noPickupBeforeInventoryReadyOrBeforeDueTime() {
        var request = request();
        service.accept(request.getRequestId(), request);
        advance(request, 4);
        assertThat(transactions.history(request.getRequestId(), 0)).hasSize(1);
        ready(request);
        transactions.advance(request.getRequestId());
        assertThat(transactions.history(request.getRequestId(), 0)).hasSize(1);
        advance(request, 1);
        assertThat(transactions.query(request.getRequestId()).getStage()).isEqualTo(DeliveryStage.PICKED_UP);
    }

    @Test
    void repeatedRequestReturnsOriginalReceiptWithoutResettingProgress() {
        var request = request();
        var original = service.accept(request.getRequestId(), request);
        ready(request);
        advance(request, 2);
        assertThat(service.accept(request.getRequestId(), request)).usingRecursiveComparison().isEqualTo(original);
        assertThat(transactions.query(request.getRequestId()).getStage()).isEqualTo(DeliveryStage.IN_TRANSIT);
        assertThat(events.count()).isEqualTo(3);
    }

    @Test
    void changedRequestCannotReuseIdentity() {
        var request = request();
        service.accept(request.getRequestId(), request);
        request.setRecipientEmail("changed@example.test");
        assertThatThrownBy(() -> service.accept(request.getRequestId(), request)).isInstanceOf(DeliveryException.class).hasMessage("REQUEST_ID_CONFLICT");
        assertThat(events.count()).isEqualTo(1);
    }

    @Test
    void invalidAllocationAndPathIdentityAreRejectedBeforePersistence() {
        var request = request();
        request.setQuantity(10);
        assertThatThrownBy(() -> service.accept(request.getRequestId(), request)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.accept(UUID.randomUUID(), request())).isInstanceOf(IllegalArgumentException.class);
        assertThat(plans.count()).isZero();
    }

    @Test
    void abortCreatesTombstoneAndFencesLateAcceptance() {
        var request = request();
        var command = command(request, List.of());
        var result = service.control(request.getRequestId(), "ABORT_IF_UNACCEPTED", command);
        assertThat(result.getControl().isRequestFenced()).isTrue();
        assertThat(result.getControl().isPickedUp()).isFalse();
        assertThat(service.accept(request.getRequestId(), request).getStatus()).isEqualTo(OperationStatus.DECLINED);
        assertThat(transactions.queryControl(request.getRequestId(), command.getOperationId())).usingRecursiveComparison().isEqualTo(result);
        assertThat(events.count()).isZero();
    }

    @Test
    void acceptedRequestRefusesCustomerAbortWithStoreCompatibleEvidence() {
        var request = request();
        service.accept(request.getRequestId(), request);
        var result = service.control(request.getRequestId(), "ABORT_IF_UNACCEPTED", command(request, List.of()));
        assertThat(result.getStatus()).isEqualTo(OperationStatus.DECLINED);
        assertThat(result.getReasonCode()).isEqualTo("ALREADY_ACCEPTED");
        assertThat(result.getControl().getAction()).isEqualTo("ABORT_IF_UNACCEPTED");
        assertThat(plans.findById(request.getRequestId()).orElseThrow().isFenced()).isFalse();
    }

    @Test
    void systemStopPersistsPickedUpEvidenceAndPreventsFurtherStages() {
        var request = request();
        service.accept(request.getRequestId(), request);
        ready(request);
        advance(request, 1);
        var result = service.control(request.getRequestId(), "SYSTEM_STOP", command(request, List.of()));
        assertThat(result.getControl().isSystemStopped()).isTrue();
        assertThat(result.getControl().isPickedUp()).isTrue();
        advance(request, 3);
        assertThat(events.count()).isEqualTo(2);
        assertThat(service.accept(request.getRequestId(), request).getReasonCode()).isEqualTo("REQUEST_FENCED");
    }

    @Test
    void systemStopBeforeAcceptanceAlsoFencesLateRequest() {
        var request = request();
        var result = service.control(request.getRequestId(), "SYSTEM_STOP", command(request, List.of()));
        assertThat(result.getControl().isSystemStopped()).isTrue();
        assertThat(service.accept(request.getRequestId(), request).getStatus()).isEqualTo(OperationStatus.DECLINED);
        assertThat(events.count()).isZero();
    }

    @Test
    void deliveredStateCannotBeReversedBySystemStop() {
        var request = request();
        service.accept(request.getRequestId(), request);
        ready(request);
        advance(request, 3);
        var result = service.control(request.getRequestId(), "SYSTEM_STOP", command(request, List.of()));
        assertThat(result.getStatus()).isEqualTo(OperationStatus.DECLINED);
        assertThat(result.getReasonCode()).isEqualTo("ALREADY_DELIVERED");
    }

    @Test
    void readyRequiresExactlyAllReservationReferencesAndDoesNotResetTimer() {
        var request = request();
        service.accept(request.getRequestId(), request);
        assertThat(service.control(request.getRequestId(), "INVENTORY_READY", command(request, List.of("a"))).getStatus()).isEqualTo(OperationStatus.DECLINED);
        ready(request);
        Instant due = plans.findById(request.getRequestId()).orElseThrow().getNextStageAt();
        clock.now = clock.now.plusSeconds(2);
        ready(request);
        assertThat(plans.findById(request.getRequestId()).orElseThrow().getNextStageAt()).isEqualTo(due);
    }

    @Test
    void repeatedControlIsStableAndChangedContentOrActionConflicts() {
        var request = request();
        var command = command(request, List.of());
        var original = service.control(request.getRequestId(), "ABORT_IF_UNACCEPTED", command);
        assertThat(service.control(request.getRequestId(), "ABORT_IF_UNACCEPTED", command)).usingRecursiveComparison().isEqualTo(original);
        assertThatThrownBy(() -> service.control(request.getRequestId(), "SYSTEM_STOP", command)).hasMessage("OPERATION_ID_CONFLICT");
        command.setReasonCode("changed");
        assertThatThrownBy(() -> service.control(request.getRequestId(), "ABORT_IF_UNACCEPTED", command)).hasMessage("OPERATION_ID_CONFLICT");
    }

    @Test
    void unrelatedOrderCannotMutateExistingRequest() {
        var request = request();
        service.accept(request.getRequestId(), request);
        var command = command(request, List.of());
        command.setOrderId(UUID.randomUUID());
        assertThatThrownBy(() -> service.control(request.getRequestId(), "SYSTEM_STOP", command)).hasMessage("ORDER_ID_CONFLICT");
    }

    @Test
    void deterministicLossIsTerminalAndSampleIsPersisted() {
        configureLoss(DeliveryStage.PICKED_UP);
        var request = request();
        service.accept(request.getRequestId(), request);
        assertThat(plans.findById(request.getRequestId()).orElseThrow().getLossAtSequence()).isEqualTo(3);
        ready(request);
        advance(request, 5);
        assertThat(transactions.history(request.getRequestId(), 0)).extracting(DeliveryStageChanged::getStage)
                .containsExactly(DeliveryStage.REQUEST_RECEIVED, DeliveryStage.PICKED_UP, DeliveryStage.LOST);
        assertThat(plans.findById(request.getRequestId()).orElseThrow().isPickedUp()).isTrue();
    }

    @Test
    void lossBeforePickupHasNoPickedUpEvidence() {
        configureLoss(DeliveryStage.REQUEST_RECEIVED);
        var request = request();
        service.accept(request.getRequestId(), request);
        ready(request);
        advance(request, 1);
        assertThat(transactions.query(request.getRequestId()).getStage()).isEqualTo(DeliveryStage.LOST);
        assertThat(plans.findById(request.getRequestId()).orElseThrow().isPickedUp()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = DeliveryStage.class, names = {"IN_TRANSIT", "DELIVERED"})
    void failedFinalDeliveryAttemptNeverEmitsDeliveredThenLoss(DeliveryStage checkpoint) {
        configureLoss(checkpoint);
        var request = request();
        service.accept(request.getRequestId(), request);
        ready(request);
        advance(request, 5);
        assertThat(transactions.history(request.getRequestId(), 0)).extracting(DeliveryStageChanged::getStage)
                .containsExactly(DeliveryStage.REQUEST_RECEIVED, DeliveryStage.PICKED_UP, DeliveryStage.IN_TRANSIT, DeliveryStage.LOST);
    }

    @Test
    void stageSpecificProbabilityIsAppliedAndSavedWithoutResamplingOnReplay() {
        var current = simulation.current();
        simulation.update(new PolicyUpdate(UUID.randomUUID(), current.revision(), "tester", "certain stage loss", 5000, 0,
                Map.of(DeliveryStage.PICKED_UP, 1.0), null));
        var request = request();
        service.accept(request.getRequestId(), request);
        service.accept(request.getRequestId(), request);
        assertThat(plans.findById(request.getRequestId()).orElseThrow().getLossAtSequence()).isEqualTo(3);
        ready(request);
        advance(request, 3);
        assertThat(transactions.query(request.getRequestId()).getStage()).isEqualTo(DeliveryStage.LOST);
    }

    @Test
    void policyUpdatesAreAuditedVersionedAndOnlyAffectNewRequests() {
        var request = request();
        service.accept(request.getRequestId(), request);
        var old = simulation.current();
        var update = new PolicyUpdate(UUID.randomUUID(), old.revision(), "tester", "demo", 100, 0, Map.of(), DeliveryStage.DELIVERED);
        var result = simulation.update(update);
        assertThat(simulation.update(update)).isEqualTo(result);
        assertThat(changes.count()).isEqualTo(1);
        assertThat(plans.findById(request.getRequestId()).orElseThrow().getStageDelayMs()).isEqualTo(5000);
        var next = request();
        service.accept(next.getRequestId(), next);
        assertThat(plans.findById(next.getRequestId()).orElseThrow().getStageDelayMs()).isEqualTo(100);
        assertThatThrownBy(() -> simulation.update(new PolicyUpdate(UUID.randomUUID(), old.revision(), "tester", "stale", 200, 0, Map.of(), null)))
                .hasMessage("POLICY_VERSION_CONFLICT");
    }

    @RepeatedTest(5)
    void concurrentAcceptAndAbortSerializeWithoutAcceptingAfterSuccessfulFence() throws Exception {
        var request = request();
        var gate = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var accept = executor.submit(() -> { gate.await(); return service.accept(request.getRequestId(), request); });
            var abort = executor.submit(() -> { gate.await(); return service.control(request.getRequestId(), "ABORT_IF_UNACCEPTED", command(request, List.of())); });
            gate.countDown();
            var accepted = accept.get(15, TimeUnit.SECONDS);
            var aborted = abort.get(15, TimeUnit.SECONDS);
            assertThat(accepted.getStatus() == OperationStatus.SUCCEEDED && aborted.getStatus() == OperationStatus.SUCCEEDED).isFalse();
            assertThat(events.count()).isEqualTo(accepted.getStatus() == OperationStatus.SUCCEEDED ? 1 : 0);
        } finally { executor.shutdownNow(); }
    }

    @Test
    void concurrentStageWorkersCreateOnlyOneNextEvent() throws Exception {
        var request = request();
        service.accept(request.getRequestId(), request);
        ready(request);
        clock.now = clock.now.plusSeconds(5);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> transactions.advance(request.getRequestId()));
            var second = executor.submit(() -> transactions.advance(request.getRequestId()));
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
            assertThat(events.count()).isEqualTo(2);
        } finally { executor.shutdownNow(); }
    }

    @Test
    void sameControlIdAcrossConcurrentRequestsCannotOverwriteTheWinningProof() throws Exception {
        var first = request();
        var second = request();
        UUID operation = UUID.randomUUID();
        var firstCommand = new DeliveryControlCommand(operation, first.getOrderId(), "TEST", List.of());
        var secondCommand = new DeliveryControlCommand(operation, second.getOrderId(), "TEST", List.of());
        var gate = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var a = executor.submit(() -> { gate.await(); return tryAbort(first, firstCommand); });
            var b = executor.submit(() -> { gate.await(); return tryAbort(second, secondCommand); });
            gate.countDown();
            assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
            assertThat(controls.count()).isEqualTo(1);
            var winner = controls.findById(operation).orElseThrow();
            assertThat(winner.getRequestId()).isIn(first.getRequestId(), second.getRequestId());
            assertThat(transactions.queryControl(winner.getRequestId(), operation).getControl().isRequestFenced()).isTrue();
        } finally { executor.shutdownNow(); }
    }

    private boolean tryAbort(DeliveryRequest request, DeliveryControlCommand command) {
        try {
            service.control(request.getRequestId(), "ABORT_IF_UNACCEPTED", command);
            return true;
        } catch (DeliveryException conflict) {
            assertThat(conflict).hasMessage("OPERATION_ID_CONFLICT");
            return false;
        }
    }

    @Test
    void publicationLeaseRecoveryIgnoresStaleCompletionAndPreservesEnvelope() {
        var request = request();
        service.accept(request.getRequestId(), request);
        var event = events.findAll().get(0);
        var first = outbox.claim(event.getEventId());
        assertThat(outbox.claim(event.getEventId())).isNull();
        clock.now = clock.now.plusSeconds(16);
        var recovered = outbox.claim(event.getEventId());
        assertThat(recovered.envelopeJson()).isEqualTo(first.envelopeJson());
        outbox.complete(first, true);
        assertThat(maintenance.query(event.getEventId()).state()).isEqualTo("SENDING");
        outbox.complete(recovered, true);
        assertThat(maintenance.query(event.getEventId()).state()).isEqualTo("PUBLISHED");
        assertThat(outbox.claim(event.getEventId())).isNull();
    }

    @Test
    void publicationRetriesAreBoundedAndManualReplayIsAuditedAndIdempotent() {
        var request = request();
        service.accept(request.getRequestId(), request);
        var id = events.findAll().get(0).getEventId();
        for (int i = 0; i < 8; i++) {
            var claim = outbox.claim(id);
            assertThat(claim).isNotNull();
            outbox.complete(claim, false);
            clock.now = clock.now.plusSeconds(61);
        }
        assertThat(maintenance.query(id).state()).isEqualTo("ATTENTION");
        assertThat(outbox.claim(id)).isNull();
        var command = new ReplayCommand(UUID.randomUUID(), "tester", "broker restored");
        maintenance.replay(id, command);
        maintenance.replay(id, command);
        assertThat(replays.count()).isEqualTo(1);
        assertThat(maintenance.query(id).attempts()).isZero();
        assertThat(outbox.claim(id)).isNotNull();
    }

    @Test
    void httpEndpointsRequireBearerAndRejectInvalidJson() throws Exception {
        var request = request();
        String url = "/internal/v1/deliveries/" + request.getRequestId();
        http.perform(get(url)).andExpect(status().isUnauthorized());
        http.perform(put(url).header("Authorization", "Bearer test-token").contentType("application/json")
                .content(mapper.writeValueAsString(request))).andExpect(status().isOk()).andExpect(jsonPath("pickupArranged").value(true));
        http.perform(get(url + "/events?afterSequence=-1").header("Authorization", "Bearer test-token")).andExpect(status().isBadRequest());
        http.perform(put(url).header("Authorization", "Bearer test-token").contentType("application/json")
                .content("{\"unexpected\":true}")).andExpect(status().isBadRequest());
        http.perform(get(url + "/controls/" + UUID.randomUUID()).header("Authorization", "Bearer test-token")).andExpect(status().isNotFound());
    }

    private void configureLoss(DeliveryStage stage) {
        var current = simulation.current();
        simulation.update(new PolicyUpdate(UUID.randomUUID(), current.revision(), "tester", "force loss", 5000, 0, Map.of(), stage));
    }

    private void ready(DeliveryRequest request) {
        var refs = request.getPickups().stream().map(PickupAllocation::getReservationRef).toList();
        assertThat(service.control(request.getRequestId(), "INVENTORY_READY", command(request, refs)).getStatus()).isEqualTo(OperationStatus.SUCCEEDED);
    }

    private void advance(DeliveryRequest request, int count) {
        for (int i = 0; i < count; i++) {
            clock.now = clock.now.plusSeconds(5);
            transactions.advance(request.getRequestId());
        }
    }

    private DeliveryControlCommand command(DeliveryRequest request, List<String> refs) {
        return new DeliveryControlCommand(UUID.randomUUID(), request.getOrderId(), "TEST", refs);
    }

    static DeliveryRequest request() {
        UUID product = UUID.randomUUID();
        return new DeliveryRequest(UUID.randomUUID(), UUID.randomUUID(), product, 3,
                List.of(new PickupAllocation(UUID.randomUUID(), product, 1, "a"), new PickupAllocation(UUID.randomUUID(), product, 2, "b")),
                new DeliveryAddress("1 University Ave", "Sydney", "2006", "AU"), "customer@example.test");
    }

    @TestConfiguration
    static class TestClockConfiguration {
        @Bean @Primary MutableClock mutableClock() { return new MutableClock(); }
    }

    static class MutableClock extends Clock {
        volatile Instant now = Instant.parse("2026-10-21T00:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
}
