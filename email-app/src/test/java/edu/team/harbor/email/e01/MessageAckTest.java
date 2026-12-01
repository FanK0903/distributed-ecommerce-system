package edu.team.harbor.email.e01;

import com.rabbitmq.client.Channel;
import edu.team.harbor.email.messaging.service.*;
import edu.team.harbor.email.notification.service.NotificationAcceptanceService;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.*;
import static org.mockito.Mockito.*;

class MessageAckTest {
    @Test void acknowledgesOnlyAfterInboxTransactionReturns() throws Exception {
        var inbox = mock(NotificationAcceptanceService.class); var failures = mock(FailureTransactionService.class); var channel = mock(Channel.class);
        var message = message(); new EmailMessageListener(inbox, failures).consume("email-test", message, channel);
        var order = inOrder(inbox, channel); order.verify(inbox).process(eq("email-test"), any(), any()); order.verify(channel).basicAck(7, false);
        verifyNoInteractions(failures);
    }
    @Test void failedTransactionAcknowledgesOnlyAfterRetryIntentPersists() throws Exception {
        var inbox = mock(NotificationAcceptanceService.class); var failures = mock(FailureTransactionService.class); var channel = mock(Channel.class);
        doThrow(new MessageRejectedException("ORPHAN", false)).when(inbox).process(anyString(), any(), any());
        new EmailMessageListener(inbox, failures).consume("email-test", message(), channel);
        var order = inOrder(failures, channel); order.verify(failures).record(anyString(), any(), any(), any(), eq(0), eq("ORPHAN"), eq(false)); order.verify(channel).basicAck(7, false);
    }
    @Test void databaseFailureCannotAcknowledgeLostRetryIntent() throws Exception {
        var inbox = mock(NotificationAcceptanceService.class); var failures = mock(FailureTransactionService.class); var channel = mock(Channel.class);
        doThrow(new IllegalStateException()).when(inbox).process(anyString(), any(), any());
        doThrow(new IllegalStateException()).when(failures).record(anyString(), any(), any(), any(), anyInt(), anyString(), anyBoolean());
        new EmailMessageListener(inbox, failures).consume("email-test", message(), channel);
        verify(channel, never()).basicAck(anyLong(), anyBoolean()); verify(channel).basicReject(7, true);
    }
    @Test void oversizedMessageIsDeadLetteredOnlyAfterBoundedFailureRecordCommits() throws Exception {
        var inbox = mock(NotificationAcceptanceService.class); var failures = mock(FailureTransactionService.class); var channel = mock(Channel.class);
        doThrow(new MessageRejectedException("MESSAGE_TOO_LARGE", true)).when(inbox).process(anyString(), any(), any());
        var p = new MessageProperties(); p.setDeliveryTag(7);
        new EmailMessageListener(inbox, failures).consume("email-test", new Message(new byte[65537], p), channel);
        var order = inOrder(failures, channel); order.verify(failures).record(anyString(), any(), any(), any(), eq(0), eq("MESSAGE_TOO_LARGE"), eq(true));
        order.verify(channel).basicReject(7, false); verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }
    private Message message() { var properties = new MessageProperties(); properties.setDeliveryTag(7); return new Message("{}".getBytes(), properties); }
}
