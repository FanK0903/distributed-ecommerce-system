package edu.team.harbor.email.e01;
import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.MessagingConfig;
import edu.team.harbor.email.messaging.repository.*;
import edu.team.harbor.email.messaging.service.*;
import edu.team.harbor.email.notification.repository.EmailNotificationRepository;
import edu.team.harbor.email.notification.model.EmailState;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.*;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import java.time.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

@Tag("rabbit") @DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={"spring.jpa.hibernate.ddl-auto=create-drop","harbor.email.sending-enabled=false","harbor.messaging.poll-delay-ms=100","harbor.infrastructure.retry-delay-ms=200"})
class EmailBrokerTest {
    static final String PREFIX="harbor.email-e01-test."+UUID.randomUUID();
    @Autowired RabbitTemplate template;
    @Autowired RabbitAdmin admin;
    @Autowired RabbitListenerEndpointRegistry registry;
    @Autowired MessagingConfig topology;
    @Autowired EmailNotificationRepository notifications;
    @Autowired InboxMessageRepository inbox;
    @Autowired MessageFailureRepository failures;
    @Autowired OutboxMessageRepository outbox;
    @Autowired ConfirmedPublisher publisher;
    @DynamicPropertySource static void config(DynamicPropertyRegistry p) {
        EmailPostgresTest.configureDatabase(p,"EMAIL_BROKER_TEST_DB_URL","harbor_email_broker_test");
        p.add("spring.rabbitmq.username",()->System.getenv("EMAIL_TEST_RABBIT_USERNAME"));p.add("spring.rabbitmq.password",()->System.getenv("EMAIL_TEST_RABBIT_PASSWORD"));
        p.add("spring.rabbitmq.virtual-host",()->System.getenv("EMAIL_TEST_RABBIT_VHOST"));
        p.add("harbor.email.queue",()->PREFIX+".main");p.add("harbor.email.events-exchange",()->PREFIX+".events");
        p.add("harbor.email.retry-exchange",()->PREFIX+".retry");p.add("harbor.email.dead-exchange",()->PREFIX+".dead");
    }
    @BeforeEach void clean() {admin.purgeQueue(topology.getQueue()+".dlq",false);}
    @AfterAll void cleanup() {
        registry.stop();
        for(String q:List.of(topology.getQueue(),topology.getQueue()+".retry",topology.getQueue()+".dlq"))admin.deleteQueue(q);
        for(String e:List.of(topology.getEventsExchange(),topology.getRetryExchange(),topology.getDeadExchange()))admin.deleteExchange(e);
    }
    boolean publish(MessageEnvelope<NotificationCommand> e,String exchange,String route) {
        return publisher.publish(new OutboxTransactionService.Claim(UUID.randomUUID(),e.getMessageId(),exchange,route,
                Base64.getEncoder().encodeToString(Fixtures.bytes(e)),e.getCorrelationId(),0,UUID.randomUUID()));
    }
    void send(MessageEnvelope<NotificationCommand> e) {assertTrue(publish(e,topology.getEventsExchange(),MessageTypes.NOTIFICATION_SEND));}
    @Test void realListenerReceivesEightTypesAndDeduplicatesWithoutSending() throws Exception {
        long before=notifications.count();var e=Fixtures.command(NotificationType.PICKED_UP);send(e);send(e);
        for(var type:NotificationType.values())send(Fixtures.command(type));
        await(()->notifications.count()==before+9);
        assertTrue(notifications.findAll().stream().allMatch(x->x.getState()==EmailState.READY&&x.getSentAt()==null));
        assertFalse(outbox.findAll().stream().anyMatch(x->x.getRoutingKey().equals(MessageTypes.NOTIFICATION_RESULT)));
    }
    @Test void invalidCommandIsPersistedAndActuallyRoutedToDeadLetterQueue() throws Exception {
        var e=Fixtures.command(NotificationType.ORDER_CANCELLED);e.setProducer("intruder");send(e);
        var dead=awaitMessage(topology.getQueue()+".dlq");assertArrayEquals(Fixtures.bytes(e),dead.getBody());
        assertTrue(failures.findAll().stream().anyMatch(x->x.getMessageId().equals(e.getMessageId())));
    }
    @Test void conflictDoesNotOverwriteOriginalOrProduceBusinessFailureResult() throws Exception {
        var e=Fixtures.command(NotificationType.REFUND_PENDING);send(e);await(()->notifications.findByNotificationId(e.getPayload().getNotificationId()).isPresent());
        e.setMessageId(UUID.randomUUID());e.getPayload().setRecipient("other@example.test");send(e);awaitMessage(topology.getQueue()+".dlq");
        assertEquals("customer@example.test",notifications.findByNotificationId(e.getPayload().getNotificationId()).orElseThrow().getRecipient());
        assertFalse(outbox.findAll().stream().anyMatch(x->x.getRoutingKey().equals(MessageTypes.NOTIFICATION_RESULT)));
    }
    @Test void stoppedListenerKeepsDurableCommandThenResumes() throws Exception {
        registry.stop();var e=Fixtures.command(NotificationType.REFUND_REVIEW);
        try {send(e);assertTrue(notifications.findByNotificationId(e.getPayload().getNotificationId()).isEmpty());
            assertTrue(admin.getQueueInfo(topology.getQueue()).getMessageCount()>=1);
        } finally {registry.start();}
        await(()->notifications.findByNotificationId(e.getPayload().getNotificationId()).isPresent());
    }
    @Test void oversizedBodyIsDeadLetteredWholeButDatabaseSnapshotIsBounded() throws Exception {
        var p=new MessageProperties();var id=UUID.randomUUID();p.setMessageId(id.toString());p.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        byte[] body=new byte[70000];template.send(topology.getEventsExchange(),MessageTypes.NOTIFICATION_SEND,new Message(body,p));
        assertEquals(70000,awaitMessage(topology.getQueue()+".dlq").getBody().length);
        var failure=failures.findAll().stream().filter(x->x.getMessageId().equals(id)).findFirst().orElseThrow();
        assertEquals(65536,Base64.getDecoder().decode(failure.getBodyBase64()).length);
    }
    @Test void retryTtlPreservesIdentityAndRoutesToListener() throws Exception {
        var e=Fixtures.command(NotificationType.REFUND_SUCCEEDED);assertTrue(publish(e,topology.getRetryExchange(),topology.getQueue()));
        await(()->notifications.findByNotificationId(e.getPayload().getNotificationId()).isPresent());
    }
    @Test void mandatoryReturnIsNotSuccessfulPublish() {assertFalse(publish(Fixtures.command(NotificationType.DELIVERED),topology.getEventsExchange(),"unrouted"));}
    static void await(BooleanSupplier condition) throws Exception {
        long until=System.nanoTime()+Duration.ofSeconds(15).toNanos();while(System.nanoTime()<until){if(condition.getAsBoolean())return;Thread.sleep(100);}fail("Email integration condition not met before timeout");
    }
    Message awaitMessage(String queue) throws Exception {
        long until=System.nanoTime()+Duration.ofSeconds(15).toNanos();while(System.nanoTime()<until){var m=template.receive(queue);if(m!=null)return m;Thread.sleep(100);}throw new AssertionError("Expected Email broker message before timeout");
    }
}
