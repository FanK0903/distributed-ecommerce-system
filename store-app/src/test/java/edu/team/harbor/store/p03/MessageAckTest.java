package edu.team.harbor.store.p03;

import com.rabbitmq.client.Channel;
import edu.team.harbor.store.messaging.service.*;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.*;
import static org.mockito.Mockito.*;

class MessageAckTest {
    @Test void acknowledgesOnlyAfterInboxTransactionReturns() throws Exception {
        var inbox = mock(InboxTransactionService.class); var failures = mock(FailureTransactionService.class); var channel = mock(Channel.class);
        var message = message(); new StoreMessageListener(inbox, failures).consume(MessagingConfig.DELIVERY_QUEUE, message, channel);
        var order = inOrder(inbox, channel); order.verify(inbox).process(eq(MessagingConfig.DELIVERY_QUEUE), any(), any()); order.verify(channel).basicAck(7, false);
        verifyNoInteractions(failures);
    }
    @Test void failedTransactionAcknowledgesOnlyAfterRetryIntentPersists() throws Exception {
        var inbox = mock(InboxTransactionService.class); var failures = mock(FailureTransactionService.class); var channel = mock(Channel.class);
        doThrow(new MessageRejectedException("ORPHAN", false)).when(inbox).process(anyString(), any(), any());
        new StoreMessageListener(inbox, failures).consume(MessagingConfig.DELIVERY_QUEUE, message(), channel);
        var order = inOrder(failures, channel); order.verify(failures).record(anyString(), any(), any(), any(), eq(0), eq("ORPHAN"), eq(false)); order.verify(channel).basicAck(7, false);
    }
    @Test void databaseFailureCannotAcknowledgeLostRetryIntent() throws Exception {
        var inbox = mock(InboxTransactionService.class); var failures = mock(FailureTransactionService.class); var channel = mock(Channel.class);
        doThrow(new IllegalStateException()).when(inbox).process(anyString(), any(), any());
        doThrow(new IllegalStateException()).when(failures).record(anyString(), any(), any(), any(), anyInt(), anyString(), anyBoolean());
        new StoreMessageListener(inbox, failures).consume(MessagingConfig.DELIVERY_QUEUE, message(), channel);
        verify(channel, never()).basicAck(anyLong(), anyBoolean()); verify(channel).basicReject(7, true);
    }
    private Message message() { var properties = new MessageProperties(); properties.setDeliveryTag(7); return new Message("{}".getBytes(), properties); }
}
