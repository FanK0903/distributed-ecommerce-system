package edu.team.harbor.email.e01;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.*;
import edu.team.harbor.email.notification.model.*;
import edu.team.harbor.email.notification.repository.*;
import edu.team.harbor.email.notification.service.*;
import edu.team.harbor.email.messaging.model.*;
import edu.team.harbor.email.messaging.repository.*;
import edu.team.harbor.email.messaging.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.messaging.enabled=false",
    "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
    "management.endpoint.health.group.readiness.include=readinessState,db"})
class EmailPostgresTest {
    @Autowired NotificationAcceptanceService acceptance;
    @Autowired EmailNotificationRepository notifications;
    @Autowired InboxMessageRepository inbox;
    @Autowired OutboxMessageRepository outbox;
    @Autowired MessageFailureRepository failures;
    @Autowired OutboxTransactionService outboxService;
    @Autowired FailureTransactionService failureService;
    @Autowired PlatformTransactionManager manager;
    @Autowired PayloadCodec codec;
    @Autowired javax.sql.DataSource dataSource;
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) { configureDatabase(p,"EMAIL_TEST_DB_URL","harbor_email_test"); }
    static void configureDatabase(DynamicPropertyRegistry p,String variable,String name) {
        String url=System.getenv(variable);
        if(url==null || !url.startsWith("jdbc:postgresql://") || !("/"+name).equals(URI.create(url.substring(5)).getPath()) || URI.create(url.substring(5)).getQuery()!=null)
            throw new IllegalStateException("Explicit dedicated Email test database required.");
        p.add("spring.datasource.url",()->url); p.add("spring.datasource.username",()->System.getenv("EMAIL_TEST_DB_USERNAME"));
        p.add("spring.datasource.password",()->System.getenv("EMAIL_TEST_DB_PASSWORD"));
    }
    @BeforeEach void clean() { new TransactionTemplate(manager).executeWithoutResult(s->{inbox.deleteAllInBatch();outbox.deleteAllInBatch();failures.deleteAllInBatch();notifications.deleteAllInBatch();}); }
    void accept(MessageEnvelope<NotificationCommand> e) {acceptance.process("email-test",Fixtures.bytes(e),e.getMessageId().toString());}
    @Test void storesEightTypesWithImmutableSnapshotsButNoSendOrResult() {
        for(var type:NotificationType.values()) accept(Fixtures.command(type));
        assertEquals(8,notifications.count());assertEquals(8,inbox.count());assertEquals(0,outbox.count());
        for(var n:notifications.findAll()) {assertEquals(EmailState.READY,n.getState());assertNull(n.getSentAt());assertEquals(0,n.getAttempts());assertNotNull(n.getCommandJson());assertNotNull(n.getCreatedAt());}
    }
    @Test void completeSchemaWithPostgresIndexesIsValidatedWithoutReinitialization() throws Exception {
        try (var connection=dataSource.getConnection()) {
            assertEquals("validate",edu.team.harbor.emailbootstrap.EmailSchemaInitializer.verifySchema(connection,"harbor_email_test"));
        }
    }
    @Test void sameMessageAndNewEnvelopeSameBusinessDoNotCreateAnotherTask() {
        var e=Fixtures.command(NotificationType.DELIVERED);accept(e);accept(e);
        e.setMessageId(UUID.randomUUID());e.setOccurredAt(Instant.now());accept(e);
        assertEquals(1,notifications.count());assertEquals(2,inbox.count());assertEquals(0,outbox.count());
    }
    @Test void semanticMapOrderingIsNotConflict() {
        var e=Fixtures.command(NotificationType.PICKED_UP);accept(e);
        e.getPayload().setTemplateData(new TreeMap<>(e.getPayload().getTemplateData()));accept(e);assertEquals(1,inbox.count());
    }
    @Test void rejectsSameMessageChangedEnvelopeAndPreservesOriginal() {
        var e=Fixtures.command(NotificationType.DELIVERED);accept(e);e.setOccurredAt(Instant.now().plusSeconds(1));
        assertThrows(MessageRejectedException.class,()->accept(e));assertEquals(1,inbox.count());
    }
    @Test void rejectsModifiedRecipientTypeAndBodyWithoutChangingTask() {
        var e=Fixtures.command(NotificationType.DELIVERED);accept(e);e.setMessageId(UUID.randomUUID());
        e.getPayload().setRecipient("other@example.test");assertThrows(MessageRejectedException.class,()->accept(e));
        e.getPayload().setRecipient("customer@example.test");e.getPayload().setType(NotificationType.ORDER_CANCELLED);assertThrows(MessageRejectedException.class,()->accept(e));
        e.getPayload().setType(NotificationType.DELIVERED);e.getPayload().getTemplateData().put("body","changed");assertThrows(MessageRejectedException.class,()->accept(e));
        assertEquals("customer@example.test",notifications.findAll().get(0).getRecipient());assertEquals(1,inbox.count());
    }
    @Test void rejectsCrossedOrReusedBusinessIdentities() {
        var a=Fixtures.command(NotificationType.DELIVERED);var b=Fixtures.command(NotificationType.PICKED_UP);accept(a);accept(b);
        a.setMessageId(UUID.randomUUID());a.getPayload().setBusinessKey(b.getPayload().getBusinessKey());assertThrows(MessageRejectedException.class,()->accept(a));
        a.getPayload().setBusinessKey("fresh-key");assertThrows(MessageRejectedException.class,()->accept(a));
        a.getPayload().setNotificationId(UUID.randomUUID());a.getPayload().setBusinessKey(b.getPayload().getBusinessKey());assertThrows(MessageRejectedException.class,()->accept(a));
        assertEquals(2,notifications.count());assertEquals(2,inbox.count());
    }
    @Test void concurrentSameMessageHasOneWinnerAndAllCallsSucceed() throws Exception { concurrent(false); }
    @Test void concurrentDifferentMessagesSameBusinessHaveOneNotification() throws Exception { concurrent(true); }
    void concurrent(boolean distinct) throws Exception {
        var e=Fixtures.command(NotificationType.IN_TRANSIT);var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(4);
        try {var results=new ArrayList<Future<?>>();for(int i=0;i<4;i++) {var copy=Fixtures.MAPPER.readValue(Fixtures.bytes(e),Fixtures.MAPPER.getTypeFactory().constructParametricType(MessageEnvelope.class,NotificationCommand.class));
            @SuppressWarnings("unchecked") MessageEnvelope<NotificationCommand> value=(MessageEnvelope<NotificationCommand>)copy;
            if(distinct)value.setMessageId(UUID.randomUUID());results.add(pool.submit(()->{try{start.await();accept(value);}catch(InterruptedException x){Thread.currentThread().interrupt();throw new RuntimeException(x);}}));}
            start.countDown();for(var f:results)f.get(20,TimeUnit.SECONDS);assertEquals(1,notifications.count());assertEquals(distinct?4:1,inbox.count());
        } finally {start.countDown();pool.shutdownNow();}
    }
    @Test void transactionRollbackLeavesNoPartialInboxOrNotification() {
        var e=Fixtures.command(NotificationType.PICKED_UP);new TransactionTemplate(manager).executeWithoutResult(s->{accept(e);s.setRollbackOnly();});
        assertEquals(0,inbox.count());assertEquals(0,notifications.count());accept(e);assertEquals(1,notifications.count());
    }
    @Test void poisonFailureAndDeadIntentAreAtomicAndIdempotent() {
        byte[] body="{".getBytes();failureService.record("email-test",body,null,null,0,"INVALID_MESSAGE_CONTRACT",true);
        failureService.record("email-test",body,null,null,0,"INVALID_MESSAGE_CONTRACT",true);
        assertEquals(1,failures.count());assertEquals(1,outbox.count());assertEquals(FailureState.DEAD_LETTER,failures.findAll().get(0).getState());assertEquals(0,notifications.count());
    }
    @Test void temporaryFailureHasRetryAndFiniteDeadTransition() {
        var e=Fixtures.command(NotificationType.DELIVERED);byte[] bytes=Fixtures.bytes(e);
        failureService.record("email-test",bytes,e.getMessageId().toString(),e.getCorrelationId(),0,"DB_TRANSIENT",false);
        assertEquals(FailureState.RETRY_QUEUED,failures.findAll().get(0).getState());
        failureService.record("email-test",bytes,e.getMessageId().toString(),e.getCorrelationId(),2,"DB_TRANSIENT",false);
        assertEquals(FailureState.DEAD_LETTER,failures.findAll().get(0).getState());assertEquals(2,outbox.count());
    }
    @Test void oversizeFailureRetainsOnlyBoundedPrefixAndNoTruncatedReplayIntent() {
        failureService.record("email-test",new byte[70000],null,null,0,"MESSAGE_TOO_LARGE",true);
        assertEquals(65536,Base64.getDecoder().decode(failures.findAll().get(0).getBodyBase64()).length);assertEquals(0,outbox.count());
    }
    @Test void acceptedRetryMarksPriorFailureRecoveredInSameTransaction() {
        var e=Fixtures.command(NotificationType.DELIVERED);
        failureService.record("email-test",Fixtures.bytes(e),e.getMessageId().toString(),e.getCorrelationId(),0,"TRANSIENT",false);
        accept(e); assertEquals(FailureState.RECOVERED,failures.findAll().get(0).getState());
        failureService.record("email-test",Fixtures.bytes(e),e.getMessageId().toString(),e.getCorrelationId(),1,"LATE_FAILURE",false);
        assertEquals(FailureState.RECOVERED,failures.findAll().get(0).getState());
    }
    @Test void deadFailureCannotBeDowngradedByStaleRetry() {
        var e=Fixtures.command(NotificationType.DELIVERED);
        failureService.record("email-test",Fixtures.bytes(e),e.getMessageId().toString(),e.getCorrelationId(),2,"EXHAUSTED",false);
        failureService.record("email-test",Fixtures.bytes(e),e.getMessageId().toString(),e.getCorrelationId(),0,"LATE_RETRY",false);
        assertEquals(FailureState.DEAD_LETTER,failures.findAll().get(0).getState());assertEquals(1,outbox.count());
    }
    @Test void rolledBackFailureCannotLeaveAnAcknowledgableOutboxIntent() {
        new TransactionTemplate(manager).executeWithoutResult(s->{
            failureService.record("email-test","{".getBytes(),null,null,0,"INVALID",true);s.setRollbackOnly();
        });
        assertEquals(0,failures.count());assertEquals(0,outbox.count());
    }
    @Test void outboxClaimsFencedAndOriginalPayloadSurvivesUnknownPublish() {
        var id=UUID.randomUUID();outboxService.enqueue("failure:test",id,"events","route","{}".getBytes(),"test",0);
        var first=outboxService.claimNext().orElseThrow();assertTrue(outboxService.claimNext().isEmpty());
        new TransactionTemplate(manager).executeWithoutResult(s->outbox.findById(first.id()).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));
        var retry=outboxService.claimNext().orElseThrow();assertEquals(first.messageId(),retry.messageId());assertEquals(first.bodyBase64(),retry.bodyBase64());
        assertFalse(outboxService.complete(first,true,null));assertTrue(outboxService.complete(retry,true,null));assertEquals(OutboxState.PUBLISHED,outbox.findById(first.id()).orElseThrow().getState());
    }
}
