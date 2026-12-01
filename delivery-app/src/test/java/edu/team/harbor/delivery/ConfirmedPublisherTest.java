package edu.team.harbor.delivery;

import edu.team.harbor.delivery.messaging.*;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConfirmedPublisherTest {
    @Test
    void confirmAckUsesPersistentMessageAndStableIdentity() {
        var template = mock(RabbitTemplate.class);
        var claim = claim();
        doAnswer(call -> {
            Message message = call.getArgument(2);
            assertThat(message.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
            assertThat(message.getMessageProperties().getMessageId()).isEqualTo(claim.eventId().toString());
            assertThat(message.getMessageProperties().getCorrelationId()).isEqualTo(claim.correlationId());
            CorrelationData correlation = call.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(template).send(eq("harbor.events.v1"), eq("delivery.stage.changed.v1"), any(Message.class), any(CorrelationData.class));
        assertThat(new ConfirmedPublisher(template, "harbor.events.v1").publish(claim)).isTrue();
    }

    @Test
    void negativeConfirmDoesNotCompletePublication() {
        var template = mock(RabbitTemplate.class);
        doAnswer(call -> {
            CorrelationData correlation = call.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(false, "test"));
            return null;
        }).when(template).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        assertThat(new ConfirmedPublisher(template, "harbor.events.v1").publish(claim())).isFalse();
    }

    @Test
    void unroutableReturnOverridesPositiveConfirm() {
        var template = mock(RabbitTemplate.class);
        doAnswer(call -> {
            CorrelationData correlation = call.getArgument(3);
            correlation.setReturned(new ReturnedMessage(call.getArgument(2), 312, "NO_ROUTE", "harbor.events.v1", "delivery.stage.changed.v1"));
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(template).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        assertThat(new ConfirmedPublisher(template, "harbor.events.v1").publish(claim())).isFalse();
    }

    private OutboxTransactions.Claim claim() {
        return new OutboxTransactions.Claim(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(), "{}");
    }
}
