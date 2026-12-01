package edu.team.harbor.store.p06;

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
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("contract-test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.demo-seed.enabled=true", "harbor.demo-seed.password=demo-only-test-password", "harbor.workflow.enabled=false", "harbor.messaging.enabled=false",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState,db", "harbor.integration.service-token=p04-contract-test-token"})
class StoreDeliveryPostgresTest {
    static final ProtocolFixture fixture;
    static { try { fixture = new ProtocolFixture(); } catch (Exception exception) { throw new ExceptionInInitializerError(exception); } }
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired edu.team.harbor.store.admin.repository.AdminActionRepository audits;
    @Autowired edu.team.harbor.store.admin.service.AdminActionService adminActions;
    @Autowired edu.team.harbor.store.admin.service.DiagnosticsService diagnostics;
    @Autowired edu.team.harbor.store.admin.service.AdminProvisionService provision;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder encoder;
    @Autowired edu.team.harbor.store.messaging.service.FailureTransactionService failureService;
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
    @DynamicPropertySource static void config(DynamicPropertyRegistry properties) throws Exception {
        String url=System.getenv("STORE_P06_TEST_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql:") || !"/harbor_store_p06_test".equals(URI.create(url.substring(5)).getPath())) throw new IllegalStateException("P06 requires the dedicated harbor_store_p06_test database.");
        try(var connection=java.sql.DriverManager.getConnection(url,System.getenv("STORE_TEST_DB_USERNAME"),System.getenv("STORE_TEST_DB_PASSWORD"))){edu.team.harbor.bootstrap.SessionSchemaInitializer.initialize(connection,"harbor_store_p06_test");}
        properties.add("spring.datasource.url", () -> url); properties.add("spring.datasource.username", () -> System.getenv("STORE_TEST_DB_USERNAME")); properties.add("spring.datasource.password", () -> System.getenv("STORE_TEST_DB_PASSWORD"));
        properties.add("harbor.integration.bank-base-url", fixture::url); properties.add("harbor.integration.delivery-base-url", fixture::url);
    }
    @BeforeEach void reset() {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            audits.deleteAllInBatch();
            refunds.deleteAllInBatch(); cancellations.deleteAllInBatch(); recoveries.deleteAllInBatch();
            events.deleteAllInBatch(); inbox.deleteAllInBatch(); outbox.deleteAllInBatch(); notifications.deleteAllInBatch(); failures.deleteAllInBatch();
            attempts.deleteAllInBatch(); operations.deleteAllInBatch(); allocations.deleteAllInBatch(); addresses.deleteAllInBatch(); observations.deleteAllInBatch(); payments.deleteAllInBatch(); deliveries.deleteAllInBatch();
            history.deleteAllInBatch(); sagas.deleteAllInBatch(); orders.deleteAllInBatch();
            for (var warehouse : warehouses.findAll()) warehouse.setBaseUrl(fixture.url() + (warehouse.getWarehouseId().equals(ProtocolFixture.A) ? "/a" : "/b"));
            var account=users.findByUsername("p06-admin").orElseGet(()->new edu.team.harbor.store.auth.model.UserAccount("p06-admin",encoder.encode("TestAdminPassword123!"),"admin@example.test",edu.team.harbor.store.auth.model.UserRole.ADMIN,"not-applicable"));
            account.setEnabled(true);account.setRole(edu.team.harbor.store.auth.model.UserRole.ADMIN);users.save(account);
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

    record Session(java.net.http.HttpClient client,String csrfHeader,String csrfToken) { }
    java.net.URI uri(String path){return java.net.URI.create("http://127.0.0.1:"+port+path);}
    java.net.http.HttpResponse<String> get(java.net.http.HttpClient client,String path)throws Exception {
        return client.send(java.net.http.HttpRequest.newBuilder(uri(path)).header("Accept","text/html,application/json").GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
    }
    Session login(String username,String password)throws Exception {
        var client=java.net.http.HttpClient.newBuilder().cookieHandler(new java.net.CookieManager(null,java.net.CookiePolicy.ACCEPT_ALL)).build();
        var login=get(client,"/login");var token=java.util.regex.Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(login.body());assertTrue(token.find());
        var response=client.send(java.net.http.HttpRequest.newBuilder(uri("/login")).header("Content-Type","application/x-www-form-urlencoded")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("username="+username+"&password="+java.net.URLEncoder.encode(password,java.nio.charset.StandardCharsets.UTF_8)+"&_csrf="+java.net.URLEncoder.encode(token.group(1),java.nio.charset.StandardCharsets.UTF_8))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());assertEquals(302,response.statusCode());
        assertEquals(username.equals("p06-admin")?"/internal/diagnostics":"/products",java.net.URI.create(response.headers().firstValue("Location").orElseThrow()).getPath());
        var session=codec.tree(codec.read(get(client,"/api/v1/session").body(),java.util.Map.class));
        return new Session(client,session.path("csrfHeader").asText(),session.path("csrfToken").asText());
    }
    Session admin()throws Exception{return login("p06-admin","TestAdminPassword123!");}
    Session buyer()throws Exception{return login("customer","demo-only-test-password");}
    java.net.http.HttpResponse<String> post(Session session,String path,Object payload,boolean csrf)throws Exception {
        var builder=java.net.http.HttpRequest.newBuilder(uri(path)).header("Content-Type","application/json");if(csrf)builder.header(session.csrfHeader(),session.csrfToken());
        return session.client().send(builder.POST(java.net.http.HttpRequest.BodyPublishers.ofString(codec.json(payload))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
    }
    edu.team.harbor.store.admin.dto.AdminActionRequest action(long version,String reason){return new edu.team.harbor.store.admin.dto.AdminActionRequest(UUID.randomUUID(),version,reason);}
    ExternalOperation reviewOperation(UUID order) {
        tick(order);var op=operations.findAll().get(0);
        new TransactionTemplate(manager).executeWithoutResult(status->{var managed=operations.findByOperationId(op.getOperationId()).orElseThrow();managed.setState(OperationState.MANUAL_REVIEW);managed.setLastErrorCode("REMOTE_UNAVAILABLE");managed.setAttempts(5);});
        return operations.findByOperationId(op.getOperationId()).orElseThrow();
    }
    @Test void administratorBoundariesAndCustomerPagesAreSeparated()throws Exception {
        var anonymous=java.net.http.HttpClient.newHttpClient();assertEquals(401,get(anonymous,"/internal/api/diagnostics/orders").statusCode());assertEquals(302,get(anonymous,"/internal/diagnostics").statusCode());
        var buyer=buyer();assertEquals(403,get(buyer.client(),"/internal/api/diagnostics/orders").statusCode());assertEquals(403,get(buyer.client(),"/internal/diagnostics").statusCode());
        var admin=admin();assertEquals(200,get(admin.client(),"/internal/diagnostics").statusCode());assertEquals(403,get(admin.client(),"/api/v1/orders").statusCode());
    }
    @Test void reconciliationIsVersionedAuditedIdempotentAndKeepsOriginalOperation()throws Exception {
        UUID order=create(2);var op=reviewOperation(order);var admin=admin();var request=action(op.getVersion(),"Provider repaired; query the original reservation.");String path="/internal/api/operations/"+op.getOperationId()+"/reconcile";
        assertEquals(403,post(admin,path,request,false).statusCode());assertEquals(0,audits.count());
        var response=post(admin,path,request,true);assertEquals(202,response.statusCode(),response.body());assertEquals(202,post(admin,path,request,true).statusCode());assertEquals(1,audits.count());
        var saved=operations.findByOperationId(op.getOperationId()).orElseThrow();assertEquals(OperationState.UNKNOWN,saved.getState());assertEquals(op.getRequestJson(),saved.getRequestJson());assertEquals(op.getOperationId(),saved.getOperationId());
        var claim=workflow.claimNext().orElseThrow();assertTrue(claim.queryOnly());workflow.complete(claim,executor.execute(claim));
        assertEquals(OperationState.SUCCEEDED,operations.findByOperationId(op.getOperationId()).orElseThrow().getState());assertEquals(1,fixture.reserves.size());
        assertEquals(409,post(admin,path,new edu.team.harbor.store.admin.dto.AdminActionRequest(request.requestId(),request.expectedVersion(),"Changed intent"),true).statusCode());assertEquals(1,audits.count());
    }
    @Test void staleVersionAndMissingReasonCannotChangeAnOperation()throws Exception {
        UUID order=create(2);var op=reviewOperation(order);var admin=admin();String path="/internal/api/operations/"+op.getOperationId()+"/reconcile";
        assertEquals(409,post(admin,path,action(op.getVersion()+1,"stale window"),true).statusCode());assertEquals(400,post(admin,path,action(op.getVersion(),"   "),true).statusCode());
        assertEquals(OperationState.MANUAL_REVIEW,operations.findByOperationId(op.getOperationId()).orElseThrow().getState());assertEquals(0,audits.count());
    }
    @Test void terminalOperationsCannotBeForcedToRetry()throws Exception {
        UUID order=create(2);tick(order);var op=operations.findAll().get(0);assertEquals(OperationState.SUCCEEDED,op.getState());
        assertEquals(409,post(admin(),"/internal/api/operations/"+op.getOperationId()+"/reconcile",action(op.getVersion(),"Attempt to replay a terminal result"),true).statusCode());assertEquals(0,audits.count());
    }
    @Test void diagnosticsExcludePayloadsCredentialsAndCustomerAddress()throws Exception {
        UUID order=create(2);var op=reviewOperation(order);var admin=admin();var response=get(admin.client(),"/internal/api/diagnostics/orders/"+order);assertEquals(200,response.statusCode());
        for(String value:List.of("requestJson","responseJson","bodyBase64","passwordHash","customer@example.test","1 University Avenue","customer-account","p04-contract-test-token"))assertFalse(response.body().contains(value),value);
        assertTrue(response.body().contains(op.getOperationId().toString()));assertEquals(200,get(admin.client(),"/internal/diagnostics/orders/"+order).statusCode());
        assertEquals(200,get(admin.client(),"/internal/diagnostics/messages").statusCode());assertEquals(200,get(admin.client(),"/internal/diagnostics/actions").statusCode());
    }
    @Test void outboxReplayRetainsMessageIdAndOriginalBody()throws Exception {
        UUID order=create(2);cancellation.request(customer(),order);compensate(order);var row=outbox.findAll().get(0);
        new TransactionTemplate(manager).executeWithoutResult(status->outbox.findById(row.getId()).orElseThrow().setState(edu.team.harbor.store.messaging.model.OutboxState.MANUAL_REVIEW));
        var pending=outbox.findById(row.getId()).orElseThrow();var admin=admin();var request=action(pending.getVersion(),"Email service restored; retry publication.");String path="/internal/api/outbox/"+pending.getId()+"/replay";
        assertEquals(202,post(admin,path,request,true).statusCode());assertEquals(202,post(admin,path,request,true).statusCode());
        var saved=outbox.findById(row.getId()).orElseThrow();assertEquals(row.getMessageId(),saved.getMessageId());assertEquals(row.getBodyBase64(),saved.getBodyBase64());assertEquals(edu.team.harbor.store.messaging.model.OutboxState.READY,saved.getState());assertEquals(1,audits.count());
        assertEquals(409,post(admin,path,action(pending.getVersion(),"Stale second operator window"),true).statusCode());assertEquals(1,audits.count());
    }
    @Test void deadMessageReplayIsAuditedAndCannotMultiplyOnDuplicateRequest()throws Exception {
        UUID order=create(2);UUID id=UUID.randomUUID();byte[] body=codec.json(java.util.Map.of("messageId",id)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        failureService.record(MessagingConfig.DELIVERY_QUEUE,body,id.toString(),order.toString(),0,"INVALID_MESSAGE_CONTRACT",true);
        var row=failures.findAll().get(0);var request=action(row.getVersion(),"Reviewed malformed event; replay through the normal validator.");var admin=admin();String path="/internal/api/failures/"+row.getId()+"/replay";
        assertEquals(202,post(admin,path,request,true).statusCode());assertEquals(202,post(admin,path,request,true).statusCode());assertEquals(2,outbox.count());assertEquals(1,failures.findById(row.getId()).orElseThrow().getReplayGeneration());assertEquals(1,audits.count());
    }
    @Test void stockScanRetryRejectsOrdersWithExistingAllocations()throws Exception {
        UUID order=create(2);tick(order);new TransactionTemplate(manager).executeWithoutResult(status->{var saga=sagas.findByOrderId(order).orElseThrow();saga.setStep(SagaStep.MANUAL_REVIEW);saga.setLastErrorCode("STOCK_QUERY_REQUIRES_REVIEW");});
        var saga=sagas.findByOrderId(order).orElseThrow();assertEquals(409,post(admin(),"/internal/api/orders/"+order+"/retry-stock-scan",action(saga.getVersion(),"Check existing resources first"),true).statusCode());assertEquals(0,audits.count());
    }
    @Test void stockScanCanBeRequeuedAfterOutageWithoutChangingOrder()throws Exception {
        fixture.stockUnavailable=true;UUID order=create(2);drive(order);var saga=sagas.findByOrderId(order).orElseThrow();
        assertEquals(202,post(admin(),"/internal/api/orders/"+order+"/retry-stock-scan",action(saga.getVersion(),"Stock endpoint restored"),true).statusCode());
        assertEquals(SagaStep.RESERVING,sagas.findByOrderId(order).orElseThrow().getStep());assertEquals(0,allocations.count());assertEquals(0,fixture.transferCalls);assertEquals(1,audits.count());
    }
    @Test void disabledAdministratorSessionCannotAct()throws Exception {
        var admin=admin();new TransactionTemplate(manager).executeWithoutResult(status->users.findByUsername("p06-admin").orElseThrow().setEnabled(false));
        assertEquals(401,get(admin.client(),"/internal/api/diagnostics/orders").statusCode());assertEquals(0,audits.count());
    }
    @Test void serviceAuthorizationCannotBeBypassedByCallingJavaService() {
        var principal=new edu.team.harbor.store.auth.service.HarborUserPrincipal(users.findByUsername("customer").orElseThrow());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal,null,principal.getAuthorities()));
        try {assertThrows(org.springframework.security.access.AccessDeniedException.class,()->adminActions.perform("REPLAY_OUTBOX",UUID.randomUUID(),action(0,"Customer attempted direct service invocation")));}
        finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }
    @Test void customerSeesHtmlErrorsAndEscapedOrderDetails()throws Exception {
        var buyer=buyer();assertEquals(404,get(buyer.client(),"/orders/"+UUID.randomUUID()).statusCode());assertTrue(get(buyer.client(),"/products/not-a-uuid").body().contains("Please check your request"));
        var request=request(2);request.setDeliveryAddress("<script>alert(1)</script>");UUID order=application.create(customer(),UUID.randomUUID().toString(),request,"p06-escape").id();
        var page=get(buyer.client(),"/orders/"+order);assertEquals(200,page.statusCode(),page.body());assertFalse(page.body().contains("<script>alert(1)</script>"));assertTrue(page.body().contains("&lt;script&gt;"));assertTrue(page.body().contains("data-version="));
        assertFalse(page.body().contains("RESERVING"));assertTrue(page.body().contains("No delivery updates yet"));
    }
    @Test void completedOrderPageShowsThreeNotificationsAndCancellationIsClosed()throws Exception {
        UUID order=create(6);drive(order);var buyer=buyer();var page=get(buyer.client(),"/orders/"+order);assertEquals(200,page.statusCode());assertTrue(page.body().contains("Delivered."));assertTrue(page.body().contains("Published")==false);assertFalse(page.body().contains(">Request cancellation</button>"));assertEquals(3,notifications.count());
        var response=buyer.client().send(java.net.http.HttpRequest.newBuilder(uri("/orders/"+order+"/cancellation")).header("Content-Type","application/x-www-form-urlencoded").POST(java.net.http.HttpRequest.BodyPublishers.ofString("_csrf="+java.net.URLEncoder.encode(buyer.csrfToken(),java.nio.charset.StandardCharsets.UTF_8))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(302,response.statusCode());assertEquals(0,fixture.refundCalls);assertEquals(OrderStatus.COMPLETED,orders.findById(order).orElseThrow().getStatus());
    }
    @Test void administratorReasonIsEscapedInActionLog()throws Exception {
        UUID order=create(2);var op=reviewOperation(order);var admin=admin();assertEquals(202,post(admin,"/internal/api/operations/"+op.getOperationId()+"/reconcile",action(op.getVersion(),"<script>alert(1)</script>"),true).statusCode());
        var page=get(admin.client(),"/internal/diagnostics/actions");assertEquals(200,page.statusCode());assertFalse(page.body().contains("<script>alert(1)</script>"));assertTrue(page.body().contains("&lt;script&gt;"));
    }
    @Test void explicitAdminProvisioningIsIdempotentAndCannotPromoteACustomer()throws Exception {
        String username="provision-"+UUID.randomUUID();provision.provision("harbor_store_p06_test",username,"provision@example.test","TestProvisionPassword123!");var first=users.findByUsername(username).orElseThrow();
        provision.provision("harbor_store_p06_test",username,"provision@example.test","TestProvisionPassword123!");assertEquals(first.getId(),users.findByUsername(username).orElseThrow().getId());
        assertThrows(IllegalStateException.class,()->provision.provision("harbor_store_p06_test","customer","customer@example.test","TestProvisionPassword123!"));assertEquals(edu.team.harbor.store.auth.model.UserRole.CUSTOMER,users.findByUsername("customer").orElseThrow().getRole());
        assertThrows(IllegalStateException.class,()->provision.provision("harbor_bank","wrong-db-user","provision@example.test","TestProvisionPassword123!"));
    }
    @Test void paginatedCustomerAndAdministratorPagesHandleEmptyResults()throws Exception {
        var buyer=buyer();assertEquals(200,get(buyer.client(),"/products").statusCode());assertTrue(get(buyer.client(),"/orders").body().contains("You have no orders yet."));assertEquals(200,get(buyer.client(),"/orders?page=1").statusCode());
        assertEquals(400,get(buyer.client(),"/orders?page=-1").statusCode());var admin=admin();assertEquals(400,get(admin.client(),"/internal/api/diagnostics/orders?page=-1").statusCode());assertEquals(200,get(admin.client(),"/internal/diagnostics/messages?page=1").statusCode());
    }
}
