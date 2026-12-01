package edu.team.harbor.email.e02;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.*;
import edu.team.harbor.email.notification.service.*;
import edu.team.harbor.email.notification.repository.EmailNotificationRepository;
import edu.team.harbor.email.notification.model.EmailState;
import edu.team.harbor.email.messaging.repository.OutboxMessageRepository;
import edu.team.harbor.email.messaging.model.OutboxState;
import edu.team.harbor.email.messaging.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.amqp.core.*;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.*;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("rabbit") @DirtiesContext @TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={"spring.jpa.hibernate.ddl-auto=create-drop","harbor.email.scheduling-enabled=false","harbor.email.send.max-attempts=1"})
class ResultBrokerTest {
    static final String PREFIX="harbor.email-e02-test."+UUID.randomUUID();
    @Autowired RabbitTemplate template;
    @Autowired RabbitAdmin admin;
    @Autowired RabbitListenerEndpointRegistry registry;
    @Autowired MessagingConfig topology;
    @Autowired EmailNotificationRepository notifications;
    @Autowired OutboxMessageRepository outbox;
    @Autowired EmailSendWorker worker;
    @Autowired OutboxPublisher publisher;
    @Autowired OutboxTransactionService outboxService;
    @Autowired ConfirmedPublisher confirmed;
    @Autowired InfrastructureProperties policy;
    @Autowired PayloadCodec codec;
    @Autowired PlatformTransactionManager manager;
    @Autowired EmailSendTransactions sends;
    @Autowired edu.team.harbor.email.maintenance.service.EmailMaintenanceService maintenance;
    ConfigurableApplicationContext store;
    @DynamicPropertySource static void config(DynamicPropertyRegistry p){
        Fixtures.database(p,"EMAIL_BROKER_TEST_DB_URL","harbor_email_broker_test");
        p.add("spring.rabbitmq.username",()->System.getenv("EMAIL_TEST_RABBIT_USERNAME"));p.add("spring.rabbitmq.password",()->System.getenv("EMAIL_TEST_RABBIT_PASSWORD"));p.add("spring.rabbitmq.virtual-host",()->System.getenv("EMAIL_TEST_RABBIT_VHOST"));
        p.add("harbor.email.queue",()->PREFIX+".main");p.add("harbor.email.events-exchange",()->PREFIX+".events");p.add("harbor.email.retry-exchange",()->PREFIX+".retry");p.add("harbor.email.dead-exchange",()->PREFIX+".dead");
    }
    @BeforeAll void store(){
        String url=System.getenv("EMAIL_RECEIPT_STORE_DB_URL");
        if(url==null||!url.startsWith("jdbc:postgresql://")||!"/harbor_store_email_test".equals(java.net.URI.create(url.substring(5)).getPath())||java.net.URI.create(url.substring(5)).getQuery()!=null)throw new IllegalStateException("Dedicated Store receipt test DB required.");
        store=new SpringApplicationBuilder(edu.team.harbor.store.StoreApplication.class).web(WebApplicationType.NONE).run(
            "--spring.datasource.url="+url,"--spring.datasource.username="+System.getenv("EMAIL_RECEIPT_STORE_DB_USERNAME"),"--spring.datasource.password="+System.getenv("EMAIL_RECEIPT_STORE_DB_PASSWORD"),
            "--spring.jpa.hibernate.ddl-auto=create-drop","--harbor.messaging.enabled=false","--harbor.workflow.enabled=false","--harbor.demo-seed.enabled=true",
            "--spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration,org.springframework.boot.autoconfigure.session.SessionAutoConfiguration","--management.endpoint.health.group.readiness.include=readinessState,db");
    }
    @AfterAll void cleanup(){
        if(store!=null)store.close();registry.stop();
        for(String q:List.of(topology.getQueue(),topology.getQueue()+".retry",topology.getQueue()+".dlq",PREFIX+".results"))admin.deleteQueue(q);
        for(String e:List.of(topology.getEventsExchange(),topology.getRetryExchange(),topology.getDeadExchange()))admin.deleteExchange(e);
    }
    void resultQueue(){admin.declareQueue(new Queue(PREFIX+".results",true));admin.declareBinding(new Binding(PREFIX+".results",Binding.DestinationType.QUEUE,topology.getEventsExchange(),MessageTypes.NOTIFICATION_RESULT,null));}
    edu.team.harbor.store.messaging.model.OutboxMessage enqueueStore(NotificationType type){
        var user=store.getBean(edu.team.harbor.store.auth.repository.UserAccountRepository.class).findByUsername("customer").orElseThrow();
        var product=store.getBean(edu.team.harbor.store.catalog.repository.ProductRepository.class).findBySku("HARBOR-MUG").orElseThrow();
        UUID order=store.getBean(edu.team.harbor.store.order.service.OrderApplicationService.class).create(user.getId(),UUID.randomUUID().toString(),new edu.team.harbor.store.order.dto.CreateOrderRequest(product.getId(),1,"customer@example.test","Campus"),"email-e02-test").id();
        var command=new NotificationCommand(UUID.randomUUID(),order,order+":"+type,"customer@example.test",type,Map.of("subject","Order status","body","Status "+type));
        store.getBean(edu.team.harbor.store.notification.service.NotificationService.class).enqueueNotification(command);
        var row=store.getBean(edu.team.harbor.store.messaging.repository.OutboxMessageRepository.class).findByBusinessKey("notification:"+command.getNotificationId()).orElseThrow();
        assertTrue(confirmed.publish(new OutboxTransactionService.Claim(row.getId(),row.getMessageId(),topology.getEventsExchange(),MessageTypes.NOTIFICATION_SEND,row.getBodyBase64(),order.toString(),0,UUID.randomUUID())));
        return row;
    }
    @Test void actualStoreConsumerPersistsAllEightSentReceiptsAndIgnoresDuplicate()throws Exception {
        resultQueue();
        for(var type:NotificationType.values()){
            enqueueStore(type);await(()->notifications.findAll().stream().anyMatch(x->x.getType()==type&&x.getState()==EmailState.READY));worker.poll();publisher.poll();var receipt=receive();
            var consumer=store.getBean(edu.team.harbor.store.messaging.service.InboxTransactionService.class);
            consumer.process(edu.team.harbor.store.messaging.config.MessagingConfig.RESULT_QUEUE,receipt.getBody(),receipt.getMessageProperties().getMessageId());
            consumer.process(edu.team.harbor.store.messaging.config.MessagingConfig.RESULT_QUEUE,receipt.getBody(),receipt.getMessageProperties().getMessageId());
            var node=new com.fasterxml.jackson.databind.ObjectMapper().readTree(receipt.getBody());UUID id=UUID.fromString(node.path("payload").path("notificationId").asText());
            var saved=store.getBean(edu.team.harbor.store.notification.repository.NotificationRecordRepository.class).findByNotificationId(id).orElseThrow();assertEquals(NotificationStatus.SENT,saved.getStatus());assertNotNull(saved.getSentAt());
        }
    }
    @Test void unroutedResultRemainsPendingAndRoutingRepairDoesNotSendAgain()throws Exception {
        admin.deleteQueue(PREFIX+".results");var original=enqueueStore(NotificationType.REFUND_REVIEW);
        await(()->notifications.findAll().stream().anyMatch(x->x.getOrderId().toString().equals(original.getCorrelationId())));worker.poll();publisher.poll();
        var n=notifications.findAll().stream().filter(x->x.getOrderId().toString().equals(original.getCorrelationId())).findFirst().orElseThrow();
        var pending=outbox.findByBusinessKey("email-result:"+n.getNotificationId()+":SENT").orElseThrow();assertEquals(OutboxState.READY,pending.getState());assertEquals(EmailState.SENT,n.getState());
        resultQueue();new TransactionTemplate(manager).executeWithoutResult(s->outbox.findById(pending.getId()).orElseThrow().setNextAttemptAt(Instant.now().minusSeconds(1)));publisher.poll();receive();worker.poll();
        assertEquals(1,notifications.findById(n.getId()).orElseThrow().getAttempts());assertEquals(pending.getMessageId(),outbox.findById(pending.getId()).orElseThrow().getMessageId());
    }
    @Test void publishConfirmedBeforeLocalSaveReusesMessageIdAfterLeaseRecovery()throws Exception {
        resultQueue();var original=enqueueStore(NotificationType.REFUND_SUCCEEDED);await(()->notifications.findAll().stream().anyMatch(x->x.getOrderId().toString().equals(original.getCorrelationId())));worker.poll();
        var n=notifications.findAll().stream().filter(x->x.getOrderId().toString().equals(original.getCorrelationId())).findFirst().orElseThrow();var result=outbox.findByBusinessKey("email-result:"+n.getNotificationId()+":SENT").orElseThrow();
        var faults=mock(EmailFaultInjector.class);doThrow(new EmailFaultInjector.InjectedFault()).when(faults).hit(EmailFaultInjector.Stage.AFTER_PUBLISH,result.getMessageId());
        assertThrows(EmailFaultInjector.InjectedFault.class,()->new OutboxPublisher(outboxService,confirmed,policy,faults).poll());var first=receive();
        new TransactionTemplate(manager).executeWithoutResult(s->outbox.findById(result.getId()).orElseThrow().setLeaseUntil(Instant.now().minusSeconds(1)));publisher.poll();var second=receive();
        assertEquals(first.getMessageProperties().getMessageId(),second.getMessageProperties().getMessageId());assertArrayEquals(first.getBody(),second.getBody());assertEquals(1,notifications.findById(n.getId()).orElseThrow().getAttempts());
    }
    @Test void actualStoreAcceptsDeadThenSentAfterAuditedEmailRecovery()throws Exception {
        resultQueue();var original=enqueueStore(NotificationType.ORDER_CANCELLED);await(()->notifications.findAll().stream().anyMatch(x->x.getOrderId().toString().equals(original.getCorrelationId())));
        var claim=sends.claimNext().orElseThrow();assertTrue(sends.complete(claim,false));publisher.poll();var dead=receive();
        var consumer=store.getBean(edu.team.harbor.store.messaging.service.InboxTransactionService.class);
        consumer.process(edu.team.harbor.store.messaging.config.MessagingConfig.RESULT_QUEUE,dead.getBody(),dead.getMessageProperties().getMessageId());
        var repo=store.getBean(edu.team.harbor.store.notification.repository.NotificationRecordRepository.class);assertEquals(NotificationStatus.DEAD_LETTER,repo.findByNotificationId(claim.notificationId()).orElseThrow().getStatus());
        var row=notifications.findById(claim.id()).orElseThrow();maintenance.execute(new edu.team.harbor.email.maintenance.service.EmailMaintenanceTransactions.Request(UUID.randomUUID(),edu.team.harbor.email.maintenance.service.EmailMaintenanceTransactions.Action.RETRY_NOTIFICATION,row.getId(),row.getVersion(),"test-operator","Simulation repaired"));
        worker.poll();publisher.poll();var sent=receive();consumer.process(edu.team.harbor.store.messaging.config.MessagingConfig.RESULT_QUEUE,sent.getBody(),sent.getMessageProperties().getMessageId());
        consumer.process(edu.team.harbor.store.messaging.config.MessagingConfig.RESULT_QUEUE,dead.getBody(),dead.getMessageProperties().getMessageId());
        assertEquals(NotificationStatus.SENT,repo.findByNotificationId(claim.notificationId()).orElseThrow().getStatus());
    }
    static void await(BooleanSupplier condition)throws Exception {long until=System.nanoTime()+Duration.ofSeconds(15).toNanos();while(System.nanoTime()<until){if(condition.getAsBoolean())return;Thread.sleep(100);}fail("Expected Email result condition before timeout");}
    Message receive()throws Exception {long until=System.nanoTime()+Duration.ofSeconds(10).toNanos();while(System.nanoTime()<until){var value=template.receive(PREFIX+".results");if(value!=null)return value;Thread.sleep(100);}throw new AssertionError("Expected real result message");}
}
