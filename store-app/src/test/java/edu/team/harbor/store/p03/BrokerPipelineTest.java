package edu.team.harbor.store.p03;

import edu.team.harbor.store.config.InfrastructureProperties;
import edu.team.harbor.store.messaging.service.*;
import org.junit.jupiter.api.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("rabbit")
class BrokerPipelineTest {
    CachingConnectionFactory connection;
    RabbitAdmin admin;
    RabbitTemplate template;
    ConfirmedPublisher publisher;
    String exchange, retryExchange, deadExchange, queue;
    UUID messageId;
    @BeforeEach void setup() {
        String username = System.getenv("STORE_TEST_RABBIT_USERNAME"), password = System.getenv("STORE_TEST_RABBIT_PASSWORD");
        if (username == null || password == null) throw new IllegalStateException("Explicit local test RabbitMQ credentials are required.");
        connection = new CachingConnectionFactory("127.0.0.1", 5672); connection.setUsername(username); connection.setPassword(password);
        connection.setVirtualHost(System.getenv().getOrDefault("STORE_TEST_RABBIT_VHOST", "harbor")); connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED); connection.setPublisherReturns(true);
        admin = new RabbitAdmin(connection); template = new RabbitTemplate(connection); template.setMandatory(true);
        publisher = new ConfirmedPublisher(template, new InfrastructureProperties());
        String prefix = "harbor.p03-test." + UUID.randomUUID(); exchange = prefix + ".events"; retryExchange = prefix + ".retry"; deadExchange = prefix + ".dead"; queue = prefix + ".main"; messageId = UUID.randomUUID();
        admin.declareExchange(new TopicExchange(exchange, true, false)); admin.declareExchange(new DirectExchange(retryExchange, true, false)); admin.declareExchange(new DirectExchange(deadExchange, true, false));
        admin.declareQueue(QueueBuilder.durable(queue).quorum().deadLetterExchange(deadExchange).deadLetterRoutingKey("dead").withArgument("x-delivery-limit", 3)
                .withArgument("x-dead-letter-strategy", "at-least-once").withArgument("x-overflow", "reject-publish").build());
        admin.declareQueue(QueueBuilder.durable(queue + ".retry").quorum().ttl(200).deadLetterExchange(exchange).deadLetterRoutingKey("event")
                .withArgument("x-dead-letter-strategy", "at-least-once").withArgument("x-overflow", "reject-publish").build());
        admin.declareQueue(QueueBuilder.durable(queue + ".dlq").quorum().build());
        admin.declareBinding(new Binding(queue, Binding.DestinationType.QUEUE, exchange, "event", null));
        admin.declareBinding(new Binding(queue + ".retry", Binding.DestinationType.QUEUE, retryExchange, "retry", null));
        admin.declareBinding(new Binding(queue + ".dlq", Binding.DestinationType.QUEUE, deadExchange, "dead", null));
    }
    @AfterEach void cleanup() {
        if (admin != null) { admin.deleteQueue(queue); admin.deleteQueue(queue + ".retry"); admin.deleteQueue(queue + ".dlq"); admin.deleteExchange(exchange); admin.deleteExchange(retryExchange); admin.deleteExchange(deadExchange); }
        if (connection != null) connection.destroy();
    }
    OutboxTransactionService.Claim claim(String target, String route, int retry) {
        return new OutboxTransactionService.Claim(UUID.randomUUID(), messageId, target, route, Base64.getEncoder().encodeToString("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "broker-test", retry, UUID.randomUUID());
    }
    @Test void persistentRoutedPublishHasConfirmAndManualAck() throws Exception {
        assertTrue(publisher.publish(claim(exchange, "event", 0)));
        var channel = connection.createConnection().createChannel(false);
        try {
            var delivery = channel.basicGet(queue, false); assertNotNull(delivery); assertEquals(messageId.toString(), delivery.getProps().getMessageId());
            assertEquals(2, delivery.getProps().getDeliveryMode()); assertEquals("{}", new String(delivery.getBody()));
            channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false); assertNull(channel.basicGet(queue, false));
        } finally { channel.close(); }
    }
    @Test void ackWithMandatoryReturnIsNotPublishSuccess() { assertFalse(publisher.publish(claim(exchange, "no.binding", 0))); }
    @Test void ttlRetryReturnsSameMessageIdentityToMainQueue() throws Exception {
        assertTrue(publisher.publish(claim(retryExchange, "retry", 1)));
        Message retry = await(queue); assertEquals(messageId.toString(), retry.getMessageProperties().getMessageId());
        assertEquals(1, ((Number) retry.getMessageProperties().getHeaders().get(ConfirmedPublisher.ATTEMPT_HEADER)).intValue());
        assertEquals("{}", new String(retry.getBody()));
    }
    @Test void databaseUnavailableFallbackIsBoundedByQuorumDeliveryLimit() throws Exception {
        assertTrue(publisher.publish(claim(exchange, "event", 0)));
        var channel = connection.createConnection().createChannel(false);
        try {
            for (int i = 0; i < 8; i++) {
                var delivery = channel.basicGet(queue, false);
                if (delivery != null) channel.basicReject(delivery.getEnvelope().getDeliveryTag(), true);
                Thread.sleep(100);
            }
            var dead = await(queue + ".dlq"); assertEquals(messageId.toString(), dead.getMessageProperties().getMessageId());
        } finally { channel.close(); }
    }
    private Message await(String queueName) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        do { Message message = template.receive(queueName); if (message != null) return message; Thread.sleep(100); } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected broker message was not routed before timeout.");
    }
}
