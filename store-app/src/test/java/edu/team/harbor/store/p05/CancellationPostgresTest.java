package edu.team.harbor.store.p05;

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
class CancellationPostgresTest {
    static final ProtocolFixture fixture;
    static { try { fixture = new ProtocolFixture(); } catch (Exception exception) { throw new ExceptionInInitializerError(exception); } }
    @Autowired CancellationService cancellation;
    @Autowired CompensationService compensation;
    @Autowired CompensationCoordinator compensationCoordinator;
    @Autowired RefundRecordRepository refunds;
    @Autowired CancellationRecordRepository cancellations;
    @Autowired RecoveryRecordRepository recoveries;
    @Autowired RecoveryService recovery;
    @Autowired edu.team.harbor.store.config.InfrastructureProperties policy;
    @Autowired OrderMutationGate gate;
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
        String url=System.getenv("STORE_P05_TEST_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql:") || !"/harbor_store_p05_test".equals(URI.create(url.substring(5)).getPath())) throw new IllegalStateException("P05 requires the dedicated harbor_store_p05_test database.");
        properties.add("spring.datasource.url", () -> url); properties.add("spring.datasource.username", () -> System.getenv("STORE_TEST_DB_USERNAME")); properties.add("spring.datasource.password", () -> System.getenv("STORE_TEST_DB_PASSWORD"));
        properties.add("harbor.integration.bank-base-url", fixture::url); properties.add("harbor.integration.delivery-base-url", fixture::url);
    }
    @BeforeEach void reset() {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            refunds.deleteAllInBatch(); cancellations.deleteAllInBatch(); recoveries.deleteAllInBatch();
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

    void until(UUID order,SagaStep wanted) {
        for(int i=0;i<35;i++) { if(sagas.findByOrderId(order).orElseThrow().getStep()==wanted)return; tick(order); }
        fail("Did not reach "+wanted+": "+sagas.findByOrderId(order).orElseThrow().getStep());
    }
    void compensate(UUID order) {
        for(int i=0;i<35;i++) {
            due(order); compensation.workOne();
            for(int j=0;j<15;j++){var next=workflow.claimNext();if(next.isEmpty())break;workflow.complete(next.get(),executor.execute(next.get()));}
            if(sagas.findByOrderId(order).orElseThrow().getStep()==SagaStep.DONE)return;
        }
        fail("Compensation incomplete: "+query.detail(customer(),order)+" / "+operations.findAll().stream().map(o->o.getType()+":"+o.getState()+":"+o.getLastErrorCode()).toList());
    }
    void done(UUID order) {
        assertEquals(OrderStatus.CANCELLED,orders.findById(order).orElseThrow().getStatus());assertEquals(SagaStep.DONE,sagas.findByOrderId(order).orElseThrow().getStep());
        assertTrue(cancellations.findByOrderId(order).orElseThrow().isComplete());assertEquals(0,fixture.readyCalls);
    }
    @Test void cancelBeforeAnyIntentIsIdempotentAndNeedsNoRefund() {
        UUID order=create(6);cancellation.request(customer(),order);cancellation.request(customer(),order);compensate(order);done(order);
        assertEquals(0,fixture.transferCalls);assertEquals(0,fixture.deliveryCalls);assertEquals(0,refunds.count());
        assertEquals(RefundState.NOT_REQUIRED,query.detail(customer(),order).progress().refund().state());assertEquals(2,notifications.count());
    }
    @Test void cancelQueuedReservationsPreventsEveryFirstSend() {
        UUID order=create(9);due(order);coordinator.workOne();assertEquals(2,operations.count());cancellation.request(customer(),order);compensate(order);done(order);
        assertTrue(operations.findAll().stream().allMatch(o->o.getState()==OperationState.CANCELLED));assertTrue(fixture.reserves.isEmpty());
    }
    @Test void reservedStockIsReleasedWithoutRefundingAnUnsentPayment() {
        UUID order=create(9);tick(order);cancellation.request(customer(),order);compensate(order);done(order);
        assertEquals(2,fixture.releaseCalls);assertEquals(0,fixture.restoreCalls);assertEquals(0,fixture.refundCalls);assertEquals(4,fixture.onHand.get(ProtocolFixture.A));assertEquals(7,fixture.onHand.get(ProtocolFixture.B));
    }
    @Test void paidOrderCancelledBeforeFirstDeliveryGetsOneOriginalRefund() {
        UUID order=create(9);until(order,SagaStep.READY_TO_DISPATCH);cancellation.request(customer(),order);compensate(order);done(order);
        assertEquals(1,fixture.transferCalls);assertEquals(1,fixture.refundEffects);assertEquals(2,fixture.releaseCalls);assertEquals(0,fixture.deliveryCalls);
        assertEquals(RefundState.SUCCEEDED,refunds.findByOrderId(order).orElseThrow().getState());
        for(int i=0;i<3;i++){cancellation.request(customer(),order);due(order);compensation.workOne();}assertEquals(1,fixture.refundCalls);assertEquals(2,fixture.releaseCalls);assertEquals(3,notifications.count());
    }
    @Test void preparedDeliveryIntentDoesNotCloseCancellationWindow() {
        UUID order=create(6);until(order,SagaStep.READY_TO_DISPATCH);due(order);coordinator.workOne();
        assertTrue(deliveries.findByOrderId(order).isPresent());assertNull(deliveries.findByOrderId(order).orElseThrow().getFirstSendAttemptAt());
        cancellation.request(customer(),order);compensate(order);done(order);assertEquals(0,fixture.deliveryCalls);
    }
    @Test void acceptedDeliveryRejectsCustomerCancellation() {
        fixture.holdHistory=true;UUID order=create(6);until(order,SagaStep.FINALISING);
        var error=assertThrows(edu.team.harbor.store.errors.StoreException.class,()->cancellation.request(customer(),order));assertEquals(org.springframework.http.HttpStatus.CONFLICT,error.getStatus());
        assertFalse(orders.findById(order).orElseThrow().isCancelRequested());assertEquals(0,cancellations.count());assertEquals(0,fixture.refundCalls);
    }
    @Test void customerCannotCancelAnotherCustomersOrder() {
        UUID order=create(2);UUID other=users.findAll().stream().map(u->u.getId()).filter(id->!id.equals(customer())).findFirst().orElseThrow();
        var error=assertThrows(edu.team.harbor.store.errors.StoreException.class,()->cancellation.request(other,order));assertEquals(org.springframework.http.HttpStatus.NOT_FOUND,error.getStatus());assertEquals(0,cancellations.count());
    }
    @Test void paymentTimeoutThenCancellationFindsLateDebitAndRefunds() {
        fixture.bankResponseLost=true;UUID order=create(6);tick(order);tick(order);assertEquals(OperationState.UNKNOWN,operations.findByOrderIdAndBusinessKey(order,"normal:payment").orElseThrow().getState());
        cancellation.request(customer(),order);compensate(order);done(order);assertEquals(1,fixture.transferCalls);assertEquals(1,fixture.refundEffects);assertEquals(0,fixture.deliveryCalls);
    }
    @Test void notFoundTransferStaysUnresolvedThenLateDebitIsReconciled() {
        fixture.bankResponseLost=true;fixture.transferInvisible=true;UUID order=create(6);tick(order);tick(order);cancellation.request(customer(),order);
        for(int i=0;i<3;i++){due(order);compensation.workOne();var next=workflow.claimNext();if(next.isPresent())workflow.complete(next.get(),executor.execute(next.get()));}
        assertEquals(SagaStep.COMPENSATING,sagas.findByOrderId(order).orElseThrow().getStep());assertEquals(0,refunds.count());assertFalse(cancellations.findByOrderId(order).orElseThrow().isComplete());
        fixture.transferInvisible=false;compensate(order);done(order);assertEquals(1,fixture.refundEffects);assertEquals(1,fixture.transferCalls);
    }
    @Test void declinedPaymentReleasesBothWarehousesAndDoesNotRefund() {
        fixture.bankDeclines=true;UUID order=create(9);drive(order);compensate(order);done(order);assertEquals(2,fixture.releaseCalls);assertEquals(0,fixture.refundCalls);
        assertEquals(RefundState.NOT_REQUIRED,query.detail(customer(),order).progress().refund().state());
    }
    @Test void partialReservationFailureReleasesOnlySuccessfulReservation() {
        fixture.reserveBDeclines=true;UUID order=create(9);drive(order);compensate(order);done(order);assertEquals(1,fixture.releaseCalls);assertEquals(0,fixture.transferCalls);
    }
    @Test void refundResponseLossQueriesOriginalIdWithoutSecondRefund() {
        fixture.refundResponseLost=true;UUID order=create(6);until(order,SagaStep.READY_TO_DISPATCH);cancellation.request(customer(),order);compensate(order);done(order);
        assertEquals(1,fixture.refundCalls);assertEquals(1,fixture.refundEffects);assertEquals(RefundState.SUCCEEDED,refunds.findByOrderId(order).orElseThrow().getState());
    }
    @Test void releaseResponseLossQueriesOriginalReservationWithoutSecondRelease() {
        fixture.releaseResponseLost=true;UUID order=create(6);tick(order);cancellation.request(customer(),order);compensate(order);done(order);assertEquals(1,fixture.releaseCalls);
    }
    @Test void unknownUnacceptedDeliveryUsesDurableAbortFence() {
        fixture.deliveryNeverAccepted=true;fixture.abortResponseLost=true;UUID order=create(6);until(order,SagaStep.DISPATCH_UNKNOWN);cancellation.request(customer(),order);
        assertEquals(CancellationState.PENDING_ELIGIBILITY,cancellations.findByOrderId(order).orElseThrow().getState());compensate(order);done(order);
        assertEquals(1,fixture.abortCalls);assertEquals(1,fixture.refundEffects);assertEquals(1,fixture.releaseCalls);assertEquals(0,fixture.restoreCalls);
        var delivery=deliveries.findByOrderId(order).orElseThrow();assertTrue(fixture.fenced.contains(delivery.getRequestId()));
        var command=codec.read(operations.findByOperationId(delivery.getRequestId()).orElseThrow().getRequestJson(),DeliveryRequest.class);
        assertEquals(OperationStatus.DECLINED,deliveryPort.requestDelivery(command).getStatus());assertEquals(0,fixture.requests.size());
    }
    @Autowired edu.team.harbor.store.order.service.port.DeliveryPort deliveryPort;
    @Test void abortRefusalRestoresNormalWorkflowWithoutRefund() {
        fixture.deliveryResponseLost=true;fixture.deliveryQueryInvisible=true;fixture.holdHistory=true;UUID order=create(6);until(order,SagaStep.DISPATCH_UNKNOWN);cancellation.request(customer(),order);
        for(int i=0;i<8 && cancellations.findByOrderId(order).orElseThrow().getState()!=CancellationState.REJECTED;i++){
            due(order);compensation.workOne();for(int j=0;j<4;j++){var next=workflow.claimNext();if(next.isEmpty())break;workflow.complete(next.get(),executor.execute(next.get()));}
        }
        assertEquals(CancellationState.REJECTED,cancellations.findByOrderId(order).orElseThrow().getState());assertFalse(orders.findById(order).orElseThrow().isCancelRequested());assertEquals(0,fixture.refundCalls);assertEquals(0,fixture.releaseCalls);
        fixture.deliveryQueryInvisible=false;fixture.holdHistory=false;drive(order);assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus());
    }
    @Test void lostDeliveryStopsAndRestoresSimulatedStockWithOneRefund() {
        fixture.lostDelivery=true;fixture.stopResponseLost=true;UUID order=create(9);drive(order);assertEquals(SagaStep.COMPENSATING,sagas.findByOrderId(order).orElseThrow().getStep());
        compensate(order);assertEquals(OrderStatus.CANCELLED,orders.findById(order).orElseThrow().getStatus());assertEquals(SagaStep.DONE,sagas.findByOrderId(order).orElseThrow().getStep());
        assertEquals(1,fixture.stopCalls);assertEquals(2,fixture.restoreCalls);assertEquals(2,fixture.simulatedRestorations);assertEquals(1,fixture.refundEffects);assertEquals(4,fixture.onHand.get(ProtocolFixture.A));assertEquals(7,fixture.onHand.get(ProtocolFixture.B));
    }
    @Test void expiredRefundLeaseAfterExternalEffectIsRecoveredWithoutResending() {
        UUID order=create(6);until(order,SagaStep.READY_TO_DISPATCH);cancellation.request(customer(),order);due(order);compensation.workOne();
        WorkflowTransactionService.Claim abandoned=null;
        for(int i=0;i<6;i++){var claim=workflow.claimNext().orElseThrow();if(claim.type()==OperationType.BANK_REFUND){assertEquals(OperationState.SUCCEEDED,executor.execute(claim).state());abandoned=claim;break;}workflow.complete(claim,executor.execute(claim));}
        assertNotNull(abandoned);UUID op=abandoned.operationId();new TransactionTemplate(manager).executeWithoutResult(status->operations.findByOperationId(op).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));
        compensate(order);done(order);assertEquals(1,fixture.refundCalls);assertEquals(1,fixture.refundEffects);assertTrue(attempts.findByOperationIdOrderByCreatedAtAsc(op).stream().anyMatch(a->a.getState()==OperationState.SUCCEEDED));
    }
    @Test void boundedRecoveryRequeuesOnlyQueriesAndSurvivesPersistedRoundState() {
        fixture.bankResponseLost=true;UUID order=create(6);tick(order);tick(order);var op=operations.findByOrderIdAndBusinessKey(order,"normal:payment").orElseThrow();
        new TransactionTemplate(manager).executeWithoutResult(status->{var managed=operations.findByOperationId(op.getOperationId()).orElseThrow();managed.setState(OperationState.MANUAL_REVIEW);managed.setLastErrorCode("REMOTE_NOT_FOUND");managed.setNextAttemptAt(Instant.now().minusSeconds(1));});
        recovery.scan();assertEquals(OperationState.UNKNOWN,operations.findByOperationId(op.getOperationId()).orElseThrow().getState());
        var claim=workflow.claimNext().orElseThrow();assertTrue(claim.queryOnly());workflow.complete(claim,executor.execute(claim));assertEquals(1,fixture.transferCalls);assertEquals(1,recoveries.count());
        var r=recoveries.findAll().get(0);assertEquals(1,r.getRounds());
    }
    @Test void protocolFailureIsNeverAutomaticallyReplayed() {
        UUID order=create(6);tick(order);var op=operations.findAll().get(0);new TransactionTemplate(manager).executeWithoutResult(status->{var managed=operations.findByOperationId(op.getOperationId()).orElseThrow();managed.setState(OperationState.MANUAL_REVIEW);managed.setLastErrorCode("REMOTE_INVALID_RESULT");managed.setNextAttemptAt(Instant.now().minusSeconds(1));});
        recovery.scan();assertEquals(OperationState.MANUAL_REVIEW,operations.findByOperationId(op.getOperationId()).orElseThrow().getState());assertEquals(0,recoveries.count());
    }
    @Test void staleSuccessfulPaymentReplyReopensQueryAndCancellationRefund() {
        UUID order=create(6);tick(order);due(order);coordinator.workOne();var old=workflow.claimNext().orElseThrow();assertEquals(OperationType.BANK_TRANSFER,old.type());var success=executor.execute(old);
        new TransactionTemplate(manager).executeWithoutResult(status->operations.findByOperationId(old.operationId()).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));
        var newer=workflow.claimNext().orElseThrow();cancellation.request(customer(),order);assertFalse(workflow.complete(old,success));
        assertEquals(OperationState.UNKNOWN,operations.findByOperationId(old.operationId()).orElseThrow().getState());assertFalse(workflow.complete(newer,new WorkflowTransactionService.Outcome(OperationState.UNKNOWN,null,"REMOTE_NOT_FOUND")));
        compensate(order);done(order);assertEquals(1,fixture.transferCalls);assertEquals(1,fixture.refundEffects);
    }
    @Test void processGateSerializesCancellationWithInProgressSend() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var pool=java.util.concurrent.Executors.newFixedThreadPool(2);UUID order=create(2);
        try {
            var sender=pool.submit(()->gate.run(()->{entered.countDown();try{assertTrue(release.await(5,java.util.concurrent.TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}return true;}));
            assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));var cancel=pool.submit(()->cancellation.request(customer(),order));
            assertThrows(java.util.concurrent.TimeoutException.class,()->cancel.get(150,java.util.concurrent.TimeUnit.MILLISECONDS));release.countDown();sender.get(5,java.util.concurrent.TimeUnit.SECONDS);cancel.get(5,java.util.concurrent.TimeUnit.SECONDS);
            compensate(order);done(order);
        } finally {release.countDown();pool.shutdownNow();}
    }
    @Test void realJarRestartAfterRefundEffectRecoversOriginalOperation() throws Exception {
        UUID order=create(6);until(order,SagaStep.READY_TO_DISPATCH);
        String url=System.getenv("STORE_P05_TEST_DB_URL");
        try(var connection=java.sql.DriverManager.getConnection(url,System.getenv("STORE_TEST_DB_USERNAME"),System.getenv("STORE_TEST_DB_PASSWORD"))){
            edu.team.harbor.bootstrap.SessionSchemaInitializer.initialize(connection,"harbor_store_p05_test");
        }
        java.nio.file.Path jar=java.nio.file.Path.of("build/libs/store-app-0.1.0-SNAPSHOT.jar").toAbsolutePath();
        assertTrue(java.nio.file.Files.exists(jar),jar.toString());
        int port;try(var socket=new java.net.ServerSocket(0)){port=socket.getLocalPort();}
        var client=java.net.http.HttpClient.newBuilder().cookieHandler(new java.net.CookieManager(null,java.net.CookiePolicy.ACCEPT_ALL)).build();
        java.net.URI base=java.net.URI.create("http://127.0.0.1:"+port);
        fixture.refundBlock=true;
        Process first=null,second=null;
        try {
            first=startJar(jar,port);ready(client,base,first);
            var login=httpGet(client,base.resolve("/login"));var token=java.util.regex.Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(login.body());assertTrue(token.find());
            var signed=client.send(java.net.http.HttpRequest.newBuilder(base.resolve("/login")).header("Content-Type","application/x-www-form-urlencoded")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("username=customer&password=demo-only-test-password&_csrf="+java.net.URLEncoder.encode(token.group(1),java.nio.charset.StandardCharsets.UTF_8))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());assertEquals(302,signed.statusCode());
            var session=codec.tree(codec.read(httpGet(client,base.resolve("/api/v1/session")).body(),java.util.Map.class));
            var cancelled=client.send(java.net.http.HttpRequest.newBuilder(base.resolve("/api/v1/orders/"+order+"/cancellation"))
                    .header(session.path("csrfHeader").asText(),session.path("csrfToken").asText()).POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build(),java.net.http.HttpResponse.BodyHandlers.ofString());assertEquals(202,cancelled.statusCode(),cancelled.body());
            assertTrue(fixture.refundEffectSignal.await(30,java.util.concurrent.TimeUnit.SECONDS),"Refund never reached external provider.");
            first.destroyForcibly();assertTrue(first.waitFor(15,java.util.concurrent.TimeUnit.SECONDS));
            var pending=operations.findByOrderIdAndBusinessKey(order,"compensation:refund").orElseThrow();assertEquals(OperationState.IN_FLIGHT,pending.getState());
            assertEquals(1,fixture.refundEffects);assertEquals(RefundState.PENDING,refunds.findByOrderId(order).orElseThrow().getState());
            fixture.refundBlock=false;fixture.releaseRefundResponse.countDown();
            second=startJar(jar,port);ready(client,base,second);
            long deadline=System.nanoTime()+java.time.Duration.ofSeconds(45).toNanos();
            while(System.nanoTime()<deadline && sagas.findByOrderId(order).orElseThrow().getStep()!=SagaStep.DONE)Thread.sleep(200);
            done(order);assertEquals(RefundState.SUCCEEDED,refunds.findByOrderId(order).orElseThrow().getState());assertEquals(1,fixture.refundCalls);assertEquals(1,fixture.refundEffects);
        } finally {
            fixture.refundBlock=false;fixture.releaseRefundResponse.countDown();
            for(var process:new Process[]{first,second})if(process!=null && process.isAlive()){process.destroy();if(!process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS);}}
        }
    }
    Process startJar(java.nio.file.Path jar,int port)throws Exception {
        var log=java.nio.file.Path.of("../.local/p05-runtime").toAbsolutePath();java.nio.file.Files.createDirectories(log);
        String javaExecutable=System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var command=new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"),"bin",javaExecutable).toString(),"-jar",jar.toString(),
                "--server.port="+port,"--spring.profiles.active=contract-test","--spring.jpa.hibernate.ddl-auto=validate",
                "--harbor.demo-seed.enabled=false","--harbor.workflow.enabled=true","--harbor.normal-orders.enabled=false","--harbor.messaging.enabled=false",
                "--spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
                "--management.endpoint.health.group.readiness.include=readinessState,db","--harbor.integration.service-token=p04-contract-test-token",
                "--harbor.integration.bank-base-url="+fixture.url(),"--harbor.integration.delivery-base-url="+fixture.url(),
                "--harbor.infrastructure.lease-duration=4s","--harbor.infrastructure.confirm-timeout=1s","--harbor.integration.read-timeout=10s");
        command.environment().put("DB_URL",System.getenv("STORE_P05_TEST_DB_URL"));command.environment().put("DB_USERNAME",System.getenv("STORE_TEST_DB_USERNAME"));command.environment().put("DB_PASSWORD",System.getenv("STORE_TEST_DB_PASSWORD"));
        command.environment().put("RABBITMQ_USERNAME","unused-test");command.environment().put("RABBITMQ_PASSWORD","unused-test");
        command.redirectErrorStream(true).redirectOutput(log.resolve("restart-"+UUID.randomUUID()+".log").toFile());return command.start();
    }
    void ready(java.net.http.HttpClient client,java.net.URI base,Process process)throws Exception {
        long deadline=System.nanoTime()+java.time.Duration.ofSeconds(45).toNanos();
        while(System.nanoTime()<deadline){assertTrue(process.isAlive(),"Store JAR exited; see .local/p05-runtime logs.");try{if(httpGet(client,base.resolve("/actuator/health/readiness")).body().contains("UP"))return;}catch(java.io.IOException ignored){}Thread.sleep(200);}
        fail("Store JAR not ready.");
    }
    java.net.http.HttpResponse<String> httpGet(java.net.http.HttpClient client,java.net.URI uri)throws Exception {
        return client.send(java.net.http.HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(3)).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test void uncertainStopBlocksAllStockRestorationUntilFenceIsConfirmed() {
        fixture.lostDelivery=true;fixture.stopUnavailable=true;UUID order=create(6);drive(order);
        due(order);compensation.workOne();for(int j=0;j<6;j++){var next=workflow.claimNext();if(next.isEmpty())break;workflow.complete(next.get(),executor.execute(next.get()));}
        due(order);compensation.workOne();assertEquals(0,fixture.restoreCalls);assertEquals(SagaStep.COMPENSATING,sagas.findByOrderId(order).orElseThrow().getStep());
        assertFalse(cancellations.findByOrderId(order).orElseThrow().isDeliverySafe());
        fixture.stopUnavailable=false;compensate(order);assertEquals(SagaStep.DONE,sagas.findByOrderId(order).orElseThrow().getStep());assertEquals(1,fixture.restoreCalls);assertEquals(1,fixture.refundEffects);
    }
    @Test void readyNeverExecutedIsQueriedThenReplayedUnderOriginalGuard() {
        fixture.readyNeverExecuted=true;UUID order=create(6);drive(order);
        assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus());assertEquals(1,fixture.readyCalls);assertEquals(1,fixture.transferCalls);assertEquals(1,fixture.commitCalls);
    }
    @Test void recoveryLimitIsDurableAndDoesNotResetAcrossScans() {
        fixture.bankResponseLost=true;UUID order=create(6);tick(order);tick(order);var op=operations.findByOrderIdAndBusinessKey(order,"normal:payment").orElseThrow();
        new TransactionTemplate(manager).executeWithoutResult(status->{var managed=operations.findByOperationId(op.getOperationId()).orElseThrow();managed.setState(OperationState.MANUAL_REVIEW);managed.setLastErrorCode("REMOTE_UNAVAILABLE");managed.setNextAttemptAt(Instant.now().minusSeconds(1));
            var record=new RecoveryRecord();record.setKind("OPERATION");record.setResourceId(op.getOperationId());record.setRounds(12);record.setNextAttemptAt(Instant.now().minusSeconds(1));recoveries.save(record);});
        recovery.scan();assertEquals(OperationState.MANUAL_REVIEW,operations.findByOperationId(op.getOperationId()).orElseThrow().getState());assertEquals(12,recoveries.findAll().get(0).getRounds());assertEquals(1,fixture.transferCalls);
    }
    @Test void outboxRecoveryKeepsSameLogicalMessageAndHasPersistentRoundCount() {
        UUID order=create(2);cancellation.request(customer(),order);compensate(order);var original=outbox.findAll().get(0);
        new TransactionTemplate(manager).executeWithoutResult(status->{var row=outbox.findById(original.getId()).orElseThrow();row.setState(edu.team.harbor.store.messaging.model.OutboxState.MANUAL_REVIEW);row.setNextAttemptAt(Instant.now().minusSeconds(1));row.setAttempts(5);});
        recovery.scan();var row=outbox.findById(original.getId()).orElseThrow();assertEquals(edu.team.harbor.store.messaging.model.OutboxState.READY,row.getState());assertEquals(original.getMessageId(),row.getMessageId());assertEquals(original.getBodyBase64(),row.getBodyBase64());assertEquals(1,recoveries.findAll().get(0).getRounds());
    }
    @Test void inconsistentCompensationEvidenceIsVisibleAndDoesNotBlockAnotherOrder() {
        UUID first=create(6);until(first,SagaStep.READY_TO_DISPATCH);cancellation.request(customer(),first);
        new TransactionTemplate(manager).executeWithoutResult(status->{
            var op=operations.findByOrderIdAndBusinessKey(first,"normal:payment").orElseThrow();
            var original=codec.read(op.getResponseJson(),TransferResult.class);
            original.setMoney(new Money(new java.math.BigDecimal("1.00"),"AUD"));op.setResponseJson(codec.json(original));
        });
        due(first);assertTrue(compensationCoordinator.workOne());
        assertEquals(SagaStep.MANUAL_REVIEW,sagas.findByOrderId(first).orElseThrow().getStep());
        assertEquals("COMPENSATION_EVIDENCE_REVIEW",cancellations.findByOrderId(first).orElseThrow().getAttentionCode());assertEquals(0,fixture.refundCalls);
        UUID second=create(2);cancellation.request(customer(),second);due(second);assertTrue(compensationCoordinator.workOne());
        assertEquals(SagaStep.DONE,sagas.findByOrderId(second).orElseThrow().getStep());assertEquals(SagaStep.MANUAL_REVIEW,sagas.findByOrderId(first).orElseThrow().getStep());
    }
    @Test void temporaryStockOutageRecoversScanWithoutAnyEarlierSideEffect() {
        fixture.stockUnavailable=true;UUID order=create(6);drive(order);assertEquals(SagaStep.MANUAL_REVIEW,sagas.findByOrderId(order).orElseThrow().getStep());assertEquals(0,fixture.transferCalls);
        due(order);recovery.scan();assertEquals(SagaStep.RESERVING,sagas.findByOrderId(order).orElseThrow().getStep());fixture.stockUnavailable=false;drive(order);assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus());assertEquals(1,fixture.transferCalls);
    }
}
