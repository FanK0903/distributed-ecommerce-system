package edu.team.harbor.delivery;

import edu.team.harbor.delivery.messaging.*;
import org.junit.jupiter.api.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@Tag("rabbit")
class DeliveryBrokerTest {
    @Test
    void realBrokerConfirmsRoutesAndReturnsUnroutableEvents() {
        String vhost = required("DELIVERY_TEST_RABBIT_VHOST");
        if (!vhost.startsWith("harbor-delivery-test-")) throw new IllegalStateException("Dedicated delivery test vhost required.");
        var factory = new CachingConnectionFactory("127.0.0.1", Integer.parseInt(System.getenv().getOrDefault("DELIVERY_TEST_RABBIT_PORT", "5672")));
        factory.setUsername(required("DELIVERY_TEST_RABBIT_USERNAME"));
        factory.setPassword(required("DELIVERY_TEST_RABBIT_PASSWORD"));
        factory.setVirtualHost(vhost);
        factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        factory.setPublisherReturns(true);
        String exchange = "delivery-test-" + UUID.randomUUID();
        String queue = exchange + ".queue";
        var admin = new RabbitAdmin(factory);
        try {
            admin.declareExchange(new TopicExchange(exchange, true, false));
            admin.declareQueue(new Queue(queue, true));
            admin.declareBinding(new Binding(queue, Binding.DestinationType.QUEUE, exchange, "delivery.stage.changed.v1", null));
            var template = new RabbitTemplate(factory);
            template.setMandatory(true);
            template.setReceiveTimeout(5000);
            var publisher = new ConfirmedPublisher(template, exchange);
            var claim = new OutboxTransactions.Claim(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(), "{\"durable\":true}");
            assertThat(publisher.publish(claim)).isTrue();
            var message = template.receive(queue);
            assertThat(message).isNotNull();
            assertThat(new String(message.getBody(), StandardCharsets.UTF_8)).isEqualTo(claim.envelopeJson());
            assertThat(message.getMessageProperties().getMessageId()).isEqualTo(claim.eventId().toString());
            assertThat(message.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
            admin.deleteQueue(queue);
            assertThat(publisher.publish(claim)).isFalse();
        } finally {
            admin.deleteQueue(queue);
            admin.deleteExchange(exchange);
            factory.destroy();
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + name);
        return value;
    }
}
