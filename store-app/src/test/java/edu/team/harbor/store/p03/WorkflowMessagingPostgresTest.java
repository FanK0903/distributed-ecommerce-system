package edu.team.harbor.store.p03;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.*;
import edu.team.harbor.store.auth.repository.UserAccountRepository;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.order.dto.CreateOrderRequest;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.order.service.*;
import edu.team.harbor.store.order.service.port.*;
import edu.team.harbor.store.order.integration.*;
import edu.team.harbor.store.messaging.model.*;
import edu.team.harbor.store.messaging.repository.*;
import edu.team.harbor.store.messaging.service.*;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import edu.team.harbor.store.notification.service.NotificationService;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.demo-seed.enabled=true", "harbor.demo-seed.password=demo-only-test-password", "harbor.workflow.enabled=false", "harbor.messaging.enabled=false",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration,org.springframework.boot.autoconfigure.session.SessionAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState,db"})
class WorkflowMessagingPostgresTest {
    @Autowired UserAccountRepository users;
    @Autowired ProductRepository products;
    @Autowired StoreOrderRepository orders;
    @Autowired OrderSagaRepository sagas;
    @Autowired OrderApplicationService orderApplication;
    @Autowired WorkflowTransactionService workflow;
    @Autowired ExternalOperationRepository operations;
    @Autowired OperationAttemptRepository attempts;
    @Autowired OutboxTransactionService outboxService;
    @Autowired OutboxMessageRepository outbox;
    @Autowired InboxTransactionService inboxService;
    @Autowired InboxMessageRepository inbox;
    @Autowired DeliveryEventRecordRepository events;
    @Autowired NotificationService notification;
    @Autowired NotificationRecordRepository notifications;
    @Autowired FailureTransactionService failuresService;
    @Autowired MessageFailureRepository failures;
    @Autowired PayloadCodec codec;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager transactionManager;
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        String url = System.getenv("STORE_P03_TEST_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql:") || !"/harbor_store_p03_test".equals(URI.create(url.substring(5)).getPath())) throw new IllegalStateException("P03 requires the dedicated harbor_store_p03_test database.");
        properties.add("spring.datasource.url", () -> url); properties.add("spring.datasource.username", () -> System.getenv("STORE_TEST_DB_USERNAME"));
        properties.add("spring.datasource.password", () -> System.getenv("STORE_TEST_DB_PASSWORD"));
    }
    @BeforeEach void cleanWorkQueues() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            attempts.deleteAllInBatch(); operations.deleteAllInBatch(); inbox.deleteAllInBatch(); events.deleteAllInBatch();
            outbox.deleteAllInBatch(); notifications.deleteAllInBatch(); failures.deleteAllInBatch();
        });
    }
    UUID order() {
        UUID user = users.findByUsername("customer").orElseThrow().getId(), product = products.findBySku("HARBOR-MUG").orElseThrow().getId();
        return orderApplication.create(user, UUID.randomUUID().toString(), new CreateOrderRequest(product, 2, "customer@example.test", "Campus"), "p03-test").id();
    }
    TransferCommand intent(UUID order, UUID id) {
        var command = new TransferCommand(id, order, "customer-account", "store-account", new Money(new BigDecimal("25.00"), "AUD"));
        workflow.prepare(order, "payment", id, OperationType.BANK_TRANSFER, SagaStep.RESERVING, null, null, command); return command;
    }
    @Test void persistedIntentIsIdempotentAndClaimsAreExclusive() throws Exception {
        UUID order = order(), id = UUID.randomUUID(); var command = intent(order, id);
        assertEquals(id, workflow.prepare(order, "payment", id, OperationType.BANK_TRANSFER, SagaStep.RESERVING, null, null, command));
        command.setMoney(new Money(new BigDecimal("26.00"), "AUD"));
        assertThrows(IllegalArgumentException.class, () -> workflow.prepare(order, "payment", id, OperationType.BANK_TRANSFER, SagaStep.RESERVING, null, null, command));
        var start = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(3);
        try {
            List<Future<Optional<WorkflowTransactionService.Claim>>> results = new ArrayList<>();
            for (int i = 0; i < 3; i++) results.add(pool.submit(() -> { start.await(); return workflow.claimNext(); }));
            start.countDown(); int claimed = 0; for (var result : results) if (result.get(15, TimeUnit.SECONDS).isPresent()) claimed++;
            assertEquals(1, claimed); assertEquals(OperationState.IN_FLIGHT, operations.findByOperationId(id).orElseThrow().getState());
        } finally { start.countDown(); pool.shutdownNow(); }
    }
    @Test void expiredLeaseQueriesOriginalIdAndFencesLateResults() {
        UUID order = order(), id = UUID.randomUUID(); intent(order, id); var first = workflow.claimNext().orElseThrow();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> operations.findByOperationId(id).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));
        var recovered = workflow.claimNext().orElseThrow(); assertTrue(recovered.queryOnly()); assertEquals(id, recovered.operationId());
        assertFalse(workflow.complete(first, new WorkflowTransactionService.Outcome(OperationState.SUCCEEDED, "{}", null)));
        assertEquals(OperationState.IN_FLIGHT, operations.findByOperationId(id).orElseThrow().getState());
        assertTrue(workflow.complete(recovered, new WorkflowTransactionService.Outcome(OperationState.UNKNOWN, null, "NOT_FOUND")));
        assertEquals(2, attempts.findByOperationIdOrderByCreatedAtAsc(id).size());
        assertFalse(attempts.findByOperationIdOrderByCreatedAtAsc(id).get(0).isApplied());
    }
    @Test void unknownQueriesDoNotRetryMutationsAndRunOutsideTransactions() {
        UUID order = order(), id = UUID.randomUUID(); var command = intent(order, id);
        var bank = mock(BankPort.class); var executor = new OperationExecutor(mock(WarehousePort.class), bank, mock(DeliveryPort.class), codec);
        when(bank.transferFunds(any())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); throw new RemoteCallException(RemoteCallException.Kind.UNKNOWN, "TIMEOUT");
        });
        var first = workflow.claimNext().orElseThrow(); workflow.complete(first, executor.execute(first));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> operations.findByOperationId(id).orElseThrow().setNextAttemptAt(Instant.now().minusSeconds(1)));
        when(bank.queryTransfer(id)).thenReturn(new TransferResult(id, OperationStatus.SUCCEEDED, "tx", command.getMoney(), null));
        var second = workflow.claimNext().orElseThrow(); assertTrue(second.queryOnly()); assertEquals(OperationState.SUCCEEDED, executor.execute(second).state());
        verify(bank, times(1)).transferFunds(any()); verify(bank, times(1)).queryTransfer(id);
        assertEquals(SagaStep.RESERVING, sagas.findByOrderId(order).orElseThrow().getStep());
    }
    @Test void retryLimitRetainsUnresolvedOperationAndGuardsSagaAdvance() {
        UUID order = order(), id = UUID.randomUUID(); intent(order, id);
        assertThrows(IllegalStateException.class, () -> workflow.advanceSaga(order, SagaStep.RESERVING, SagaStep.PAYING, List.of(id)));
        for (int i = 0; i < 5; i++) {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> operations.findByOperationId(id).orElseThrow().setNextAttemptAt(Instant.now().minusSeconds(1)));
            var claim = workflow.claimNext().orElseThrow(); workflow.complete(claim, new WorkflowTransactionService.Outcome(OperationState.UNKNOWN, null, "UNCONFIRMED"));
        }
        assertEquals(OperationState.MANUAL_REVIEW, operations.findByOperationId(id).orElseThrow().getState()); assertTrue(workflow.claimNext().isEmpty());
    }
    @Test void notificationAndOutboxAreAtomicIdempotentAndSentNeedsResult() {
        UUID order = order(); UUID notificationId = notification.stage(order, "delivery-1", NotificationType.PICKED_UP);
        assertEquals(notificationId, notification.stage(order, "delivery-1", NotificationType.PICKED_UP));
        assertEquals(1, notifications.count()); assertEquals(1, outbox.count());
        var claimed = outboxService.claimNext().orElseThrow(); assertTrue(outboxService.complete(claimed, true, null));
        assertEquals(NotificationStatus.PENDING, notifications.findByNotificationId(notificationId).orElseThrow().getStatus());
        var record = notifications.findByNotificationId(notificationId).orElseThrow();
        var result = new NotificationResult(notificationId, record.getBusinessKey(), NotificationStatus.SENT, Instant.now(), null);
        var envelope = envelope(MessageTypes.NOTIFICATION_RESULT, "harbor-email", order, result);
        byte[] body = bytes(envelope); inboxService.process(MessagingConfig.RESULT_QUEUE, body, envelope.getMessageId().toString());
        inboxService.process(MessagingConfig.RESULT_QUEUE, body, envelope.getMessageId().toString());
        assertEquals(1, inbox.count()); assertEquals(NotificationStatus.SENT, notifications.findByNotificationId(notificationId).orElseThrow().getStatus());
        var delayed = envelope(MessageTypes.NOTIFICATION_RESULT, "harbor-email", order, new NotificationResult(notificationId, record.getBusinessKey(), NotificationStatus.RETRYING, null, "DELAYED"));
        inboxService.process(MessagingConfig.RESULT_QUEUE, bytes(delayed), delayed.getMessageId().toString());
        assertEquals(NotificationStatus.SENT, notifications.findByNotificationId(notificationId).orElseThrow().getStatus()); assertEquals(OrderStatus.PROCESSING, orders.findById(order).orElseThrow().getStatus());
    }
    @Test void enqueueRollbackLeavesNeitherNotificationNorOutbox() {
        UUID order = order(); long notificationsBefore = notifications.count(), outboxBefore = outbox.count();
        assertThrows(IllegalStateException.class, () -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            notification.cancellation(order); throw new IllegalStateException("Injected rollback");
        }));
        assertEquals(notificationsBefore, notifications.count()); assertEquals(outboxBefore, outbox.count());
    }
    @Test void deliveryEventsAreStagedDeduplicatedAndConflictIsolated() {
        UUID order = order(), requestId = UUID.randomUUID();
        UUID product = products.findBySku("HARBOR-MUG").orElseThrow().getId();
        var request = new DeliveryRequest(requestId, order, product, 2, List.of(new PickupAllocation(UUID.randomUUID(), product, 2, "reserve")), new DeliveryAddress("Campus", "Sydney", "2006", "AU"), "customer@example.test");
        workflow.prepare(order, "delivery", requestId, OperationType.DELIVERY_REQUEST, SagaStep.RESERVING, null, null, request);
        var event = new DeliveryStageChanged(UUID.randomUUID(), requestId, order, "delivery-1", 3, DeliveryStage.IN_TRANSIT, Instant.now(), true, null);
        var first = envelope(MessageTypes.DELIVERY_STAGE_CHANGED, "harbor-delivery", order, event);
        inboxService.process(MessagingConfig.DELIVERY_QUEUE, bytes(first), first.getMessageId().toString());
        var duplicate = envelope(MessageTypes.DELIVERY_STAGE_CHANGED, "harbor-delivery", order, event);
        inboxService.process(MessagingConfig.DELIVERY_QUEUE, bytes(duplicate), duplicate.getMessageId().toString());
        assertEquals(1, events.count()); assertEquals(2, inbox.count()); assertFalse(events.findAll().get(0).isApplied()); assertEquals(0, notifications.count());
        event.setStage(DeliveryStage.DELIVERED);
        var conflict = envelope(MessageTypes.DELIVERY_STAGE_CHANGED, "harbor-delivery", order, event);
        assertThrows(MessageRejectedException.class, () -> inboxService.process(MessagingConfig.DELIVERY_QUEUE, bytes(conflict), conflict.getMessageId().toString()));
        assertEquals(2, inbox.count()); assertEquals(1, events.count());
    }
    @Test void unknownDeliveryIntentCannotCreateOrdersOrAcknowledgeAsProcessed() {
        UUID order = order(); var event = new DeliveryStageChanged(UUID.randomUUID(), UUID.randomUUID(), order, "orphan", 1, DeliveryStage.REQUEST_RECEIVED, Instant.now(), true, null);
        var envelope = envelope(MessageTypes.DELIVERY_STAGE_CHANGED, "harbor-delivery", order, event);
        assertThrows(MessageRejectedException.class, () -> inboxService.process(MessagingConfig.DELIVERY_QUEUE, bytes(envelope), envelope.getMessageId().toString()));
        assertEquals(0, events.count()); assertEquals(0, inbox.count());
    }
    @Test void failedMessagesHaveBoundedDurableRetriesAndStableReplayIdentity() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8); UUID id = UUID.randomUUID();
        failuresService.record(MessagingConfig.DELIVERY_QUEUE, body, id.toString(), "retry-test", 0, "TEMPORARY", false);
        failuresService.record(MessagingConfig.DELIVERY_QUEUE, body, id.toString(), "retry-test", 0, "TEMPORARY", false);
        assertEquals(1, outbox.count());
        failuresService.record(MessagingConfig.DELIVERY_QUEUE, body, id.toString(), "retry-test", 1, "TEMPORARY", false);
        failuresService.record(MessagingConfig.DELIVERY_QUEUE, body, id.toString(), "retry-test", 2, "TEMPORARY", false);
        var failure = failures.findAll().get(0); assertEquals(FailureState.DEAD_LETTER, failure.getState()); assertEquals(3, failure.getAttempts());
        failuresService.replay(failure.getId()); var replay = outbox.findByBusinessKey("replay:" + failure.getId() + ":1").orElseThrow();
        assertEquals(id, replay.getMessageId()); assertEquals(Base64.getEncoder().encodeToString(body), replay.getBodyBase64());
    }
    @Test void outboxLeaseFencesOldCompletionAndUnroutableRemainsUnpublished() {
        UUID order = order(); notification.refund(order, UUID.randomUUID(), NotificationType.REFUND_PENDING);
        var first = outboxService.claimNext().orElseThrow();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> outbox.findById(first.id()).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));
        var second = outboxService.claimNext().orElseThrow(); assertEquals(first.messageId(), second.messageId());
        assertFalse(outboxService.complete(first, true, null)); assertTrue(outboxService.complete(second, false, "UNROUTABLE"));
        var saved = outbox.findById(first.id()).orElseThrow(); assertEquals(OutboxState.READY, saved.getState()); assertNull(saved.getPublishedAt());
    }
    @Test void successfulInboxReplayMarksTheFailureRecovered() {
        UUID order = order(); UUID notificationId = notification.stage(order, "delivery-recovery", NotificationType.DELIVERED);
        var record = notifications.findByNotificationId(notificationId).orElseThrow();
        var envelope = envelope(MessageTypes.NOTIFICATION_RESULT, "harbor-email", order,
                new NotificationResult(notificationId, record.getBusinessKey(), NotificationStatus.SENT, Instant.now(), null));
        byte[] body = bytes(envelope);
        failuresService.record(MessagingConfig.RESULT_QUEUE, body, null, order.toString(), 0, "TEMPORARY", false);
        assertEquals(envelope.getMessageId(), failures.findAll().get(0).getMessageId());
        inboxService.process(MessagingConfig.RESULT_QUEUE, body, envelope.getMessageId().toString());
        assertEquals(FailureState.RECOVERED, failures.findAll().get(0).getState());
        assertEquals(NotificationStatus.SENT, notifications.findByNotificationId(notificationId).orElseThrow().getStatus());
    }
    @Test void explicitSagaAdvanceRequiresSuccessfulFactsAndExpectedStep() {
        UUID order = order(), id = UUID.randomUUID(); intent(order, id);
        var claim = workflow.claimNext().orElseThrow();
        workflow.complete(claim, new WorkflowTransactionService.Outcome(OperationState.SUCCEEDED, "{}", null));
        assertEquals(SagaStep.RESERVING, sagas.findByOrderId(order).orElseThrow().getStep());
        assertThrows(IllegalStateException.class, () -> workflow.advanceSaga(order, SagaStep.RESERVING, SagaStep.TRACKING, List.of(id)));
        workflow.advanceSaga(order, SagaStep.RESERVING, SagaStep.PAYING, List.of(id));
        assertEquals(SagaStep.PAYING, sagas.findByOrderId(order).orElseThrow().getStep());
        assertThrows(IllegalStateException.class, () -> workflow.advanceSaga(order, SagaStep.RESERVING, SagaStep.PAYING, List.of(id)));
    }
    private <T> MessageEnvelope<T> envelope(String type, String producer, UUID order, T payload) { return new MessageEnvelope<>(UUID.randomUUID(), type, 1, producer, order.toString(), null, Instant.now(), payload); }
    private byte[] bytes(Object value) { return codec.json(value).getBytes(StandardCharsets.UTF_8); }
}
