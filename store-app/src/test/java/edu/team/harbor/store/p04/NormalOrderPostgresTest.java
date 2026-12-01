package edu.team.harbor.store.p04;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.auth.repository.UserAccountRepository;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.order.dto.*;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.order.service.*;
import edu.team.harbor.store.messaging.repository.*;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import edu.team.harbor.store.messaging.service.InboxTransactionService;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.net.URI;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("postgres")
@ActiveProfiles("contract-test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.demo-seed.enabled=true", "harbor.demo-seed.password=demo-only-test-password", "harbor.workflow.enabled=false", "harbor.messaging.enabled=false",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration,org.springframework.boot.autoconfigure.session.SessionAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState,db", "harbor.integration.service-token=p04-contract-test-token"})
class NormalOrderPostgresTest {
    static final ProtocolFixture fixture;
    static { try { fixture = new ProtocolFixture(); } catch (Exception exception) { throw new ExceptionInInitializerError(exception); } }
    @Autowired OrderApplicationService application;
    @Autowired OrderQueryService query;
    @Autowired UserAccountRepository users;
    @Autowired ProductRepository products;
    @Autowired StoreOrderRepository orders;
    @Autowired OrderSagaRepository sagas;
    @Autowired WarehouseRegistryRepository warehouses;
    @Autowired NormalOrderCoordinator coordinator;
    @Autowired NormalOrderTransactionService normal;
    @Autowired WorkflowTransactionService workflow;
    @Autowired OperationExecutor executor;
    @Autowired ExternalOperationRepository operations;
    @Autowired OperationAttemptRepository attempts;
    @Autowired OrderAllocationRepository allocations;
    @Autowired OrderDeliveryAddressRepository addresses;
    @Autowired StockObservationRepository observations;
    @Autowired PaymentRecordRepository payments;
    @Autowired DeliveryRecordRepository deliveries;
    @Autowired DeliveryEventRecordRepository events;
    @Autowired InboxMessageRepository inbox;
    @Autowired OutboxMessageRepository outbox;
    @Autowired MessageFailureRepository failures;
    @Autowired NotificationRecordRepository notifications;
    @Autowired OrderHistoryRepository history;
    @Autowired InboxTransactionService inboxService;
    @Autowired PayloadCodec codec;
    @Autowired PlatformTransactionManager manager;
    @DynamicPropertySource static void config(DynamicPropertyRegistry properties) {
        String url=System.getenv("STORE_P04_TEST_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql:") || !"/harbor_store_p04_test".equals(URI.create(url.substring(5)).getPath())) throw new IllegalStateException("P04 requires the dedicated harbor_store_p04_test database.");
        properties.add("spring.datasource.url", () -> url); properties.add("spring.datasource.username", () -> System.getenv("STORE_TEST_DB_USERNAME")); properties.add("spring.datasource.password", () -> System.getenv("STORE_TEST_DB_PASSWORD"));
        properties.add("harbor.integration.bank-base-url", fixture::url); properties.add("harbor.integration.delivery-base-url", fixture::url);
    }
    @BeforeEach void reset() {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            events.deleteAllInBatch(); inbox.deleteAllInBatch(); outbox.deleteAllInBatch(); notifications.deleteAllInBatch(); failures.deleteAllInBatch();
            attempts.deleteAllInBatch(); operations.deleteAllInBatch(); allocations.deleteAllInBatch(); addresses.deleteAllInBatch(); observations.deleteAllInBatch(); payments.deleteAllInBatch(); deliveries.deleteAllInBatch();
            history.deleteAllInBatch(); sagas.deleteAllInBatch(); orders.deleteAllInBatch();
            for (var warehouse : warehouses.findAll()) warehouse.setBaseUrl(fixture.url() + (warehouse.getWarehouseId().equals(ProtocolFixture.A) ? "/a" : "/b"));
        }); fixture.reset();
    }
    @AfterAll static void close() { fixture.close(); }
    UUID customer() { return users.findByUsername("customer").orElseThrow().getId(); }
    CreateOrderRequest request(int quantity) {
        var request = new CreateOrderRequest(products.findBySku("HARBOR-MUG").orElseThrow().getId(), quantity, "customer@example.test", "1 University Avenue");
        request.setCity("Sydney"); request.setPostalCode("2006"); request.setCountryCode("AU"); return request;
    }
    UUID create(int quantity) { return application.create(customer(), UUID.randomUUID().toString(), request(quantity), "p04-test").id(); }
    void due(UUID order) { new TransactionTemplate(manager).executeWithoutResult(status -> {
        sagas.findByOrderId(order).orElseThrow().setNextAttemptAt(Instant.now().minusSeconds(1));
        for (var operation : operations.findAll()) operation.setNextAttemptAt(Instant.now().minusSeconds(1));
    }); }
    void tick(UUID order) {
        due(order); coordinator.workOne();
        for (int i=0; i<12; i++) { var claim=workflow.claimNext(); if (claim.isEmpty()) break; workflow.complete(claim.get(), executor.execute(claim.get())); }
    }
    void drive(UUID order) {
        for (int i=0; i<35; i++) { tick(order); SagaStep step=sagas.findByOrderId(order).orElseThrow().getStep(); if (List.of(SagaStep.DONE,SagaStep.COMPENSATING,SagaStep.MANUAL_REVIEW).contains(step)) return; }
        fail("Order did not reach a bounded result: " + sagas.findByOrderId(order).orElseThrow().getStep() + " / " + operations.findAll().stream().map(o -> o.getType()+":"+o.getState()+":"+o.getLastErrorCode()).toList());
    }
    @Test void singleWarehousePreferredAndCompletesThroughThreeNotifications() {
        UUID order=create(6); drive(order);
        assertEquals(OrderStatus.COMPLETED, orders.findById(order).orElseThrow().getStatus());
        var parts=allocations.findByOrderIdOrderByWarehouseIdAsc(order); assertEquals(1,parts.size()); assertEquals(ProtocolFixture.B,parts.get(0).getWarehouseId()); assertEquals(6,parts.get(0).getQuantity());
        assertEquals(4,fixture.onHand.get(ProtocolFixture.A)); assertEquals(1,fixture.onHand.get(ProtocolFixture.B));
        assertEquals(1,fixture.transferCalls); assertEquals(1,fixture.deliveryCalls); assertEquals(1,fixture.readyCalls);
        assertEquals(4,events.count()); assertTrue(events.findAll().stream().allMatch(e -> e.isApplied())); assertEquals(3,notifications.count()); assertEquals(3,outbox.count());
        assertTrue(notifications.findAll().stream().allMatch(n -> n.getStatus()==NotificationStatus.PENDING));
        var page=query.detail(customer(),order); assertTrue(page.progress().inventoryReady()); assertEquals(DeliveryStage.DELIVERED,page.progress().deliveryStage());
        assertTrue(fixture.timeline.indexOf("PAYMENT") < fixture.timeline.indexOf("DELIVERY")); assertTrue(fixture.timeline.indexOf("DELIVERY") < fixture.timeline.indexOf("COMMIT:"+ProtocolFixture.B));
    }
    @Test void multipleWarehousesUseCompleteDeterministicAllocation() {
        UUID order=create(9); drive(order); var parts=allocations.findByOrderIdOrderByWarehouseIdAsc(order);
        assertEquals(List.of(4,5),parts.stream().map(OrderAllocation::getQuantity).toList()); assertEquals(List.of(ProtocolFixture.A,ProtocolFixture.B),parts.stream().map(OrderAllocation::getWarehouseId).toList());
        assertEquals(0,fixture.onHand.get(ProtocolFixture.A)); assertEquals(2,fixture.onHand.get(ProtocolFixture.B)); assertEquals(2,fixture.commitCalls); assertEquals(1,fixture.transferCalls); assertEquals(1,fixture.deliveryCalls);
        assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus());
    }
    @Test void insufficientStockDoesNotReserveChargeOrDeliver() {
        UUID order=create(12); drive(order); assertEquals(SagaStep.COMPENSATING,sagas.findByOrderId(order).orElseThrow().getStep());
        assertEquals(OrderStatus.CANCELLING,orders.findById(order).orElseThrow().getStatus()); assertEquals(0,fixture.reserves.size()); assertEquals(0,fixture.transferCalls); assertEquals(0,fixture.deliveryCalls);
    }
    @Test void unavailableStockIsNotDeclaredInsufficientOrCharged() {
        fixture.stockUnavailable=true; UUID order=create(2); drive(order);
        assertEquals(SagaStep.MANUAL_REVIEW,sagas.findByOrderId(order).orElseThrow().getStep()); assertEquals(OrderStatus.PROCESSING,orders.findById(order).orElseThrow().getStatus()); assertEquals(0,fixture.transferCalls);
        assertEquals(2,observations.count()); assertTrue(observations.findAll().stream().allMatch(o -> o.getAvailable()==null));
    }
    @Test void absentProductAndKnownShortageCancelInsteadOfReview() {
        fixture.aNotStocked = true; fixture.onHand.put(ProtocolFixture.B, 3);
        UUID order = create(4); drive(order);
        assertEquals(SagaStep.COMPENSATING, sagas.findByOrderId(order).orElseThrow().getStep());
        assertEquals(OrderStatus.CANCELLING, orders.findById(order).orElseThrow().getStatus());
        assertEquals(0, fixture.transferCalls); assertEquals(0, fixture.deliveryCalls);
        var absence = observations.findByOrderIdOrderByWarehouseIdAsc(order).stream().filter(o -> o.getWarehouseId().equals(ProtocolFixture.A)).findFirst().orElseThrow();
        assertEquals("PRODUCT_NOT_STOCKED", absence.getErrorCode()); assertEquals(0, absence.getAvailable()); assertNull(absence.getOnHand());
    }
    @Test void absentProductDoesNotBlockAnotherWarehouse() {
        fixture.aNotStocked = true; fixture.onHand.put(ProtocolFixture.B, 3);
        UUID order = create(2); drive(order);
        assertEquals(OrderStatus.COMPLETED, orders.findById(order).orElseThrow().getStatus());
        assertEquals(ProtocolFixture.B, allocations.findByOrderIdOrderByWarehouseIdAsc(order).get(0).getWarehouseId());
    }
    @Test void bothKnownEmptyWarehousesCancel() {
        fixture.aNotStocked = true; fixture.onHand.put(ProtocolFixture.B, 0);
        UUID order = create(1); drive(order);
        assertEquals(SagaStep.COMPENSATING, sagas.findByOrderId(order).orElseThrow().getStep());
        assertEquals(0, fixture.reserves.size()); assertEquals(0, fixture.transferCalls);
    }
    @Test void bankDeclineNeverCreatesDeliveryOrCommitsStock() {
        fixture.bankDeclines=true; UUID order=create(6); drive(order);
        assertEquals(OperationStatus.DECLINED,payments.findByOrderId(order).orElseThrow().getStatus()); assertEquals(0,fixture.deliveryCalls); assertEquals(0,fixture.commitCalls);
        assertEquals(OrderStatus.CANCELLING,orders.findById(order).orElseThrow().getStatus()); assertEquals(7,fixture.onHand.get(ProtocolFixture.B));
    }
    @Test void paymentResponseLostQueriesSameIdBeforeDelivery() {
        fixture.bankResponseLost=true; UUID order=create(6);
        tick(order); tick(order); // reservations succeed, then initial transfer persists externally but responds 503
        assertEquals(0,fixture.deliveryCalls); assertEquals(OperationState.UNKNOWN,operations.findByOrderIdAndBusinessKey(order,"normal:payment").orElseThrow().getState());
        drive(order); assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus()); assertEquals(1,fixture.transferCalls); assertTrue(fixture.queryTransfers>0);
    }
    @Test void partialCommitUnknownDoesNotReleasePickupUntilQueryConfirmsAll() {
        fixture.commitResponseLost=true; UUID order=create(9);
        for(int i=0;i<12 && fixture.commitCalls<2;i++) tick(order);
        assertEquals(2,fixture.commitCalls); assertEquals(0,fixture.readyCalls); assertFalse(deliveries.findByOrderId(order).orElseThrow().isInventoryReady());
        drive(order); assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus()); assertEquals(2,fixture.commitCalls); assertEquals(1,fixture.readyCalls); assertEquals(1,fixture.transferCalls);
    }
    @Test void missingPickupEvidencePreventsAnyFinalInventoryCommit() {
        fixture.missingPickup=true; UUID order=create(6); drive(order);
        assertEquals(SagaStep.MANUAL_REVIEW,sagas.findByOrderId(order).orElseThrow().getStep()); assertEquals(0,fixture.commitCalls); assertEquals(0,fixture.readyCalls); assertEquals(OrderStatus.PROCESSING,orders.findById(order).orElseThrow().getStatus());
    }
    @Test void reservationRejectionPreservesPartialFactsAndDoesNotPay() {
        fixture.reserveBDeclines=true; UUID order=create(9); drive(order); assertEquals(0,fixture.transferCalls); assertEquals(0,fixture.deliveryCalls);
        assertEquals(OrderStatus.CANCELLING,orders.findById(order).orElseThrow().getStatus()); assertTrue(operations.findAll().stream().anyMatch(o -> o.getState()==OperationState.DECLINED));
    }
    @Test void outOfOrderEventsFillHistoryGapWithoutDuplicateNotifications() {
        fixture.holdHistory=true; UUID order=create(6);
        for (int i=0;i<20 && !deliveries.findByOrderId(order).map(DeliveryRecord::isInventoryReady).orElse(false);i++) tick(order);
        assertEquals(0,events.count()); assertEquals(0,notifications.count());
        var delivery=deliveries.findByOrderId(order).orElseThrow(); var event=fixture.history(delivery.getRequestId()).get(3);
        var envelope=new MessageEnvelope<>(UUID.randomUUID(),MessageTypes.DELIVERY_STAGE_CHANGED,1,"harbor-delivery",order.toString(),null,event.getOccurredAt(),event);
        inboxService.process(MessagingConfig.DELIVERY_QUEUE,codec.json(envelope).getBytes(StandardCharsets.UTF_8),envelope.getMessageId().toString());
        tick(order); assertEquals("DELIVERY_EVENT_GAP",sagas.findByOrderId(order).orElseThrow().getLastErrorCode()); assertEquals(1,events.count()); assertEquals(0,notifications.count());
        fixture.holdHistory=false; drive(order); assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus()); assertEquals(4,events.count()); assertEquals(3,notifications.count());
        for(int i=0;i<3;i++) tick(order); assertEquals(3,outbox.count());
    }
    @Test void lostDeliveryNeverCompletesOrFakesARefund() {
        fixture.lostDelivery=true; UUID order=create(6); drive(order);
        assertEquals(DeliveryStage.LOST,deliveries.findByOrderId(order).orElseThrow().getStage()); assertEquals(OrderStatus.CANCELLING,orders.findById(order).orElseThrow().getStatus());
        assertEquals(SagaStep.COMPENSATING,sagas.findByOrderId(order).orElseThrow().getStep()); assertEquals(2,notifications.count()); assertEquals(0,operations.findAll().stream().filter(o -> o.getType()==OperationType.BANK_REFUND).count());
    }
    @Test void legacyAddressIsHeldWithoutInventingShippingDetails() {
        var request=new CreateOrderRequest(products.findBySku("HARBOR-MUG").orElseThrow().getId(),1,"customer@example.test","Unstructured campus address");
        UUID order=application.create(customer(),UUID.randomUUID().toString(),request,"p04-legacy").id(); drive(order);
        assertEquals("ADDRESS_DETAILS_REQUIRED",sagas.findByOrderId(order).orElseThrow().getLastErrorCode()); assertEquals(0,fixture.transferCalls); assertEquals(0,fixture.reserves.size());
    }
    @Test void shippingIntentParticipatesInIdempotencyDigest() {
        var request=request(2); String key=UUID.randomUUID().toString(); var first=application.create(customer(),key,request,"shipping-test");
        assertEquals(first.id(),application.create(customer(),key,request,"shipping-retry").id()); request.setCity("Changed city");
        assertThrows(edu.team.harbor.store.errors.StoreException.class,()->application.create(customer(),key,request,"shipping-conflict"));
        assertEquals(1,addresses.count());
    }
    @Test void deliverySendGateRechecksPaymentEvidence() {
        UUID order=create(6);
        for(int i=0;i<15;i++) {
            due(order); coordinator.workOne();
            if(operations.findByOrderIdAndBusinessKey(order,"normal:delivery").isPresent()) break;
            for(int j=0;j<10;j++){var claim=workflow.claimNext();if(claim.isEmpty())break;workflow.complete(claim.get(),executor.execute(claim.get()));}
        }
        assertTrue(operations.findByOrderIdAndBusinessKey(order,"normal:delivery").isPresent());
        new TransactionTemplate(manager).executeWithoutResult(status->payments.findByOrderId(order).orElseThrow().setStatus(OperationStatus.UNKNOWN));
        assertTrue(workflow.claimNext().isEmpty()); assertEquals(0,fixture.deliveryCalls);
        assertEquals("NORMAL_MUTATION_GATE_REJECTED",operations.findByOrderIdAndBusinessKey(order,"normal:delivery").orElseThrow().getLastErrorCode());
    }
    @Test void expiredNormalLeaseCannotPersistAnOldStockPlan() {
        UUID order=create(9); var old=normal.claimNext().orElseThrow();
        new TransactionTemplate(manager).executeWithoutResult(status->sagas.findByOrderId(order).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));
        var fresh=normal.claimNext().orElseThrow();
        var scan=List.of(new NormalOrderTransactionService.StockResult(ProtocolFixture.A,new StockSnapshot(ProtocolFixture.A,old.productId(),4,0,4,1),null),
                new NormalOrderTransactionService.StockResult(ProtocolFixture.B,new StockSnapshot(ProtocolFixture.B,old.productId(),7,0,7,1),null));
        assertThrows(IllegalStateException.class,()->normal.plan(old,scan)); assertEquals(0,allocations.count());
        normal.plan(fresh,scan); normal.release(fresh,null); assertEquals(2,allocations.count()); assertEquals(2,operations.count());
    }
    @Test void partialStructuredAddressIsRejectedBeforePersistence() {
        var request=request(2); request.setPostalCode(null);
        assertThrows(jakarta.validation.ConstraintViolationException.class,()->application.create(customer(),UUID.randomUUID().toString(),request,"invalid-address"));
        assertEquals(0,orders.count()); assertEquals(0,addresses.count());
    }
    @Test void contradictoryTerminalEventIsIsolatedWithoutRegressingCompletion() {
        UUID order=create(6); drive(order); var delivery=deliveries.findByOrderId(order).orElseThrow();
        var late=new DeliveryStageChanged(UUID.randomUUID(),delivery.getRequestId(),order,delivery.getDeliveryRef(),5,DeliveryStage.LOST,Instant.now(),true,null);
        var envelope=new MessageEnvelope<>(UUID.randomUUID(),MessageTypes.DELIVERY_STAGE_CHANGED,1,"harbor-delivery",order.toString(),null,late.getOccurredAt(),late);
        assertThrows(edu.team.harbor.store.messaging.service.MessageRejectedException.class,()->inboxService.process(MessagingConfig.DELIVERY_QUEUE,codec.json(envelope).getBytes(StandardCharsets.UTF_8),envelope.getMessageId().toString()));
        assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus()); assertEquals(4,events.count()); assertEquals(3,notifications.count());
    }

}