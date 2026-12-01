package edu.team.harbor.email.e02;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.*;
import edu.team.harbor.email.notification.model.*;
import edu.team.harbor.email.notification.repository.*;
import edu.team.harbor.email.notification.service.*;
import edu.team.harbor.email.messaging.model.*;
import edu.team.harbor.email.messaging.repository.*;
import edu.team.harbor.email.messaging.service.*;
import edu.team.harbor.email.maintenance.service.*;
import edu.team.harbor.email.maintenance.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("postgres") @DirtiesContext
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={"spring.jpa.hibernate.ddl-auto=create-drop","harbor.messaging.enabled=false",
    "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration","management.endpoint.health.group.readiness.include=readinessState,db","harbor.email.send.max-attempts=2"})
class SendPostgresTest {
    @Autowired NotificationAcceptanceService acceptance;
    @Autowired EmailNotificationRepository notifications;
    @Autowired InboxMessageRepository inbox;
    @Autowired OutboxMessageRepository outbox;
    @Autowired MessageFailureRepository failures;
    @Autowired EmailMaintenanceActionRepository audits;
    @Autowired EmailSendTransactions sends;
    @Autowired OutboxTransactionService outboxService;
    @Autowired FailureTransactionService failureService;
    @Autowired EmailMaintenanceService maintenance;
    @Autowired InfrastructureProperties policy;
    @Autowired PayloadCodec codec;
    @Autowired PlatformTransactionManager manager;
    @Autowired EmailDiagnosticsService diagnostics;
    @Autowired javax.sql.DataSource dataSource;
    @DynamicPropertySource static void db(DynamicPropertyRegistry p){Fixtures.database(p,"EMAIL_TEST_DB_URL","harbor_email_test");}
    @BeforeEach void clean(){new TransactionTemplate(manager).executeWithoutResult(s->{inbox.deleteAllInBatch();outbox.deleteAllInBatch();failures.deleteAllInBatch();notifications.deleteAllInBatch();audits.deleteAllInBatch();});}
    EmailNotification accept(NotificationType type){var e=Fixtures.command(type);acceptance.process("email-test",codec.json(e).getBytes(java.nio.charset.StandardCharsets.UTF_8),e.getMessageId().toString());return notifications.findByNotificationId(e.getPayload().getNotificationId()).orElseThrow();}
    void due(UUID id){new TransactionTemplate(manager).executeWithoutResult(s->notifications.findById(id).orElseThrow().setNextAttemptAt(Instant.now().minusSeconds(1)));}
    void expire(UUID id){new TransactionTemplate(manager).executeWithoutResult(s->notifications.findById(id).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));}
    EmailFaultInjector noFaults(){return mock(EmailFaultInjector.class);}
    EmailMaintenanceTransactions.Request request(EmailMaintenanceTransactions.Action action,UUID id,long version){return new EmailMaintenanceTransactions.Request(UUID.randomUUID(),action,id,version,"local-operator","Provider repaired");}
    @Test void allEightTypesProduceImmutableCompleteSentResults()throws Exception {
        for(var type:NotificationType.values()){
            var n=accept(type);var claim=sends.claimNext().orElseThrow();new SimulatedEmailSender().send(claim);assertTrue(sends.complete(claim,true));
            var row=notifications.findById(n.getId()).orElseThrow();assertEquals(EmailState.SENT,row.getState());assertNotNull(row.getSentAt());
            var result=outbox.findByBusinessKey("email-result:"+row.getNotificationId()+":SENT").orElseThrow();
            var node=new com.fasterxml.jackson.databind.ObjectMapper().readTree(Base64.getDecoder().decode(result.getBodyBase64()));
            assertEquals("harbor-email",node.path("producer").asText());assertEquals(row.getOrderId().toString(),node.path("correlationId").asText());assertEquals(row.getCommandMessageId().toString(),node.path("causationId").asText());
            assertEquals(row.getNotificationId().toString(),node.path("payload").path("notificationId").asText());assertEquals(row.getBusinessKey(),node.path("payload").path("businessKey").asText());
            assertEquals("SENT",node.path("payload").path("status").asText());assertFalse(sends.complete(claim,true));
        }assertEquals(8,outbox.count());assertTrue(sends.claimNext().isEmpty());
    }
    @Test void sentAndResultOutboxRollbackTogether(){var n=accept(NotificationType.PICKED_UP);var c=sends.claimNext().orElseThrow();new TransactionTemplate(manager).executeWithoutResult(s->{assertTrue(sends.complete(c,true));s.setRollbackOnly();});assertEquals(EmailState.PROCESSING,notifications.findById(n.getId()).orElseThrow().getState());assertEquals(0,outbox.count());}
    @Test void expiredLeaseIsReclaimedAndOldWorkerCannotComplete(){var n=accept(NotificationType.PICKED_UP);var first=sends.claimNext().orElseThrow();assertTrue(sends.claimNext().isEmpty());expire(n.getId());var next=sends.claimNext().orElseThrow();assertNotEquals(first.leaseToken(),next.leaseToken());assertFalse(sends.complete(first,true));assertTrue(sends.complete(next,true));assertEquals(1,outbox.count());}
    @Test void concurrentWorkersHaveOneClaim()throws Exception {
        accept(NotificationType.PICKED_UP);var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(3);
        try{var futures=new ArrayList<Future<Optional<EmailSendTransactions.Claim>>>();for(int i=0;i<3;i++)futures.add(pool.submit(()->{start.await();return sends.claimNext();}));start.countDown();int count=0;for(var f:futures)if(f.get(15,TimeUnit.SECONDS).isPresent())count++;assertEquals(1,count);}finally{pool.shutdownNow();}
    }
    @Test void failuresBackOffAndBudgetExhaustionHasOneDeadResult(){var n=accept(NotificationType.REFUND_REVIEW);assertTrue(sends.complete(sends.claimNext().orElseThrow(),false));assertEquals(EmailState.RETRY_WAIT,notifications.findById(n.getId()).orElseThrow().getState());assertEquals(0,outbox.count());due(n.getId());assertTrue(sends.complete(sends.claimNext().orElseThrow(),false));assertEquals(EmailState.MANUAL_REVIEW,notifications.findById(n.getId()).orElseThrow().getState());assertEquals(1,outbox.count());assertTrue(sends.claimNext().isEmpty());}
    @Test void repeatedCrashClaimsReachVisibleReviewWithoutPretendingSent(){var n=accept(NotificationType.PICKED_UP);sends.claimNext().orElseThrow();expire(n.getId());sends.claimNext().orElseThrow();expire(n.getId());assertTrue(sends.claimNext().isEmpty());var row=notifications.findById(n.getId()).orElseThrow();assertEquals(EmailState.MANUAL_REVIEW,row.getState());assertNull(row.getSentAt());assertEquals(1,outbox.count());}
    @Test void beforeSendFailureNeverLogsAndIsRetried(){var n=accept(NotificationType.PICKED_UP);var sender=mock(SimulatedEmailSender.class);var faults=noFaults();doThrow(new EmailFaultInjector.InjectedFault()).when(faults).hit(EmailFaultInjector.Stage.BEFORE_SEND,n.getNotificationId());new EmailSendWorker(sends,sender,policy,faults).poll();verifyNoInteractions(sender);assertEquals(EmailState.RETRY_WAIT,notifications.findById(n.getId()).orElseThrow().getState());assertEquals(0,outbox.count());}
    @Test void afterLogFailureMayLogTwiceButCreatesOneLogicalSent(){var n=accept(NotificationType.PICKED_UP);var sender=mock(SimulatedEmailSender.class);var faults=noFaults();doThrow(new EmailFaultInjector.InjectedFault()).doNothing().when(faults).hit(EmailFaultInjector.Stage.AFTER_LOG,n.getNotificationId());var worker=new EmailSendWorker(sends,sender,policy,faults);worker.poll();due(n.getId());worker.poll();verify(sender,times(2)).send(any());assertEquals(1,notifications.count());assertEquals(1,outbox.count());assertEquals(EmailState.SENT,notifications.findById(n.getId()).orElseThrow().getState());}
    @Test void crashAfterSentCommitLeavesResultAndDoesNotSendAgain(){var n=accept(NotificationType.DELIVERED);var sender=mock(SimulatedEmailSender.class);var faults=noFaults();doThrow(new EmailFaultInjector.InjectedFault()).when(faults).hit(EmailFaultInjector.Stage.AFTER_SENT_COMMIT,n.getNotificationId());var worker=new EmailSendWorker(sends,sender,policy,faults);assertThrows(EmailFaultInjector.InjectedFault.class,worker::poll);worker.poll();verify(sender,times(1)).send(any());assertEquals(1,outbox.count());assertEquals(EmailState.SENT,notifications.findById(n.getId()).orElseThrow().getState());}
    @Test void auditRetryIsIdempotentAndCannotMutateSnapshots(){var n=accept(NotificationType.DELIVERED);new TransactionTemplate(manager).executeWithoutResult(s->notifications.findById(n.getId()).orElseThrow().setState(EmailState.MANUAL_REVIEW));var current=notifications.findById(n.getId()).orElseThrow();var request=request(EmailMaintenanceTransactions.Action.RETRY_NOTIFICATION,n.getId(),current.getVersion());var audit=maintenance.execute(request);assertEquals(audit,maintenance.execute(request));assertEquals(1,audits.count());var row=notifications.findById(n.getId()).orElseThrow();assertEquals(EmailState.READY,row.getState());assertEquals(n.getCommandJson(),row.getCommandJson());}
    @Test void maintenanceRejectsStaleTerminalInvalidAndReusedRequestIds(){var n=accept(NotificationType.DELIVERED);assertThrows(IllegalStateException.class,()->maintenance.execute(request(EmailMaintenanceTransactions.Action.RETRY_NOTIFICATION,n.getId(),n.getVersion())));new TransactionTemplate(manager).executeWithoutResult(s->notifications.findById(n.getId()).orElseThrow().setState(EmailState.MANUAL_REVIEW));assertThrows(IllegalStateException.class,()->maintenance.execute(request(EmailMaintenanceTransactions.Action.RETRY_NOTIFICATION,n.getId(),n.getVersion())));assertEquals(0,audits.count());var current=notifications.findById(n.getId()).orElseThrow();var req=request(EmailMaintenanceTransactions.Action.RETRY_NOTIFICATION,n.getId(),current.getVersion());maintenance.execute(req);assertThrows(IllegalStateException.class,()->maintenance.execute(new EmailMaintenanceTransactions.Request(req.requestId(),req.action(),req.resourceId(),req.expectedVersion(),req.actor(),"Different reason")));}
    @Test void recoveryCanReportSentAfterDeadWithoutRewritingDeadResult(){var n=accept(NotificationType.PICKED_UP);sends.complete(sends.claimNext().orElseThrow(),false);due(n.getId());sends.complete(sends.claimNext().orElseThrow(),false);var row=notifications.findById(n.getId()).orElseThrow();maintenance.execute(request(EmailMaintenanceTransactions.Action.RETRY_NOTIFICATION,row.getId(),row.getVersion()));sends.complete(sends.claimNext().orElseThrow(),true);assertEquals(2,outbox.count());assertEquals(EmailState.SENT,notifications.findById(n.getId()).orElseThrow().getState());}
    @Test void manualOutboxReplayPreservesOriginalIdAndBody(){var id=outboxService.enqueue("retry-test",UUID.randomUUID(),"events","route","{}".getBytes(),"test",0);new TransactionTemplate(manager).executeWithoutResult(s->outbox.findById(id).orElseThrow().setState(OutboxState.MANUAL_REVIEW));var before=outbox.findById(id).orElseThrow();maintenance.execute(request(EmailMaintenanceTransactions.Action.REPLAY_OUTBOX,id,before.getVersion()));var after=outbox.findById(id).orElseThrow();assertEquals(before.getMessageId(),after.getMessageId());assertEquals(before.getBodyBase64(),after.getBodyBase64());assertEquals(OutboxState.READY,after.getState());}
    @Test void failureReplayKeepsOriginalAndCannotReplayTruncatedOversize(){failureService.record("email-test","{".getBytes(),null,null,0,"INVALID",true);var failure=failures.findAll().get(0);maintenance.execute(request(EmailMaintenanceTransactions.Action.REPLAY_FAILURE,failure.getId(),failure.getVersion()));assertEquals(FailureState.REPLAY_QUEUED,failures.findById(failure.getId()).orElseThrow().getState());failureService.record("email-test",new byte[70000],null,null,0,"MESSAGE_TOO_LARGE",true);var big=failures.findAll().stream().filter(x->x.getLastErrorCode().equals("MESSAGE_TOO_LARGE")).findFirst().orElseThrow();assertThrows(IllegalStateException.class,()->maintenance.execute(request(EmailMaintenanceTransactions.Action.REPLAY_FAILURE,big.getId(),big.getVersion())));}
    @Test void publishFailureAndLeaseRecoveryNeverResendSimulatedEmail(){var n=accept(NotificationType.DELIVERED);sends.complete(sends.claimNext().orElseThrow(),true);var first=outboxService.claimNext().orElseThrow();new TransactionTemplate(manager).executeWithoutResult(s->outbox.findById(first.id()).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));var next=outboxService.claimNext().orElseThrow();assertEquals(first.messageId(),next.messageId());assertEquals(first.bodyBase64(),next.bodyBase64());assertFalse(outboxService.complete(first,true,null));assertTrue(outboxService.complete(next,false,"BROKER_UNAVAILABLE"));assertTrue(sends.claimNext().isEmpty());assertEquals(EmailState.SENT,notifications.findById(n.getId()).orElseThrow().getState());}
    @Test void diagnosticSnapshotContainsVersionsButNoRawContentOrRecipient(){accept(NotificationType.DELIVERED);String json=codec.json(diagnostics.inspect());assertTrue(json.contains("notificationId"));assertTrue(json.contains("version"));assertFalse(json.contains("customer@example.test"));assertFalse(json.contains("Status DELIVERED"));assertFalse(json.contains("commandJson"));}
    @Test void additiveAuditMigrationAndRepeatPreserveNotification()throws Exception {
        var n=accept(NotificationType.DELIVERED);
        try(var c=dataSource.getConnection()) {
            try(var ddl=c.createStatement()){ddl.execute("DROP TABLE email_maintenance_action");}
            edu.team.harbor.emailbootstrap.EmailE02SchemaInitializer.initialize(c,"harbor_email_test");
            edu.team.harbor.emailbootstrap.EmailE02SchemaInitializer.initialize(c,"harbor_email_test");
            assertEquals("validate",edu.team.harbor.emailbootstrap.EmailSchemaInitializer.verifySchema(c,"harbor_email_test"));
        }
        assertEquals(n.getCommandJson(),notifications.findById(n.getId()).orElseThrow().getCommandJson());assertEquals(0,audits.count());
    }
}
