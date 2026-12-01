package edu.team.harbor.store.p03;

import edu.team.harbor.bootstrap.P03SchemaInitializer;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import edu.team.harbor.store.config.InfrastructureProperties;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class P03FoundationTest {
    @Test void wrongDatabaseStopsBeforeMetadata() throws Exception {
        var connection = mock(Connection.class); when(connection.getCatalog()).thenReturn("harbor_bank");
        assertThrows(IllegalStateException.class, () -> P03SchemaInitializer.initialize(connection, "harbor_store")); verify(connection, never()).getMetaData();
    }
    @Test void existingP03SchemaRunsNoDdl() throws Exception {
        var connection = connection(new HashSet<>(P03SchemaInitializer.TABLES));
        P03SchemaInitializer.initialize(connection, "harbor_store"); verify(connection, never()).createStatement(); verify(connection, never()).setAutoCommit(false);
    }
    @Test void partialP03SchemaIsRefusedWithoutDdl() throws Exception {
        var connection = connection(Set.of("inbox_message"));
        assertThrows(IllegalStateException.class, () -> P03SchemaInitializer.initialize(connection, "harbor_store")); verify(connection, never()).createStatement();
    }
    @Test void topologyOwnsTwoQuorumConsumersAndSixDurableQueues() {
        var topology = new MessagingConfig().storeTopology(new InfrastructureProperties());
        var queues = topology.getDeclarablesByType(org.springframework.amqp.core.Queue.class);
        assertEquals(6, queues.size());
        for (var queue : queues) { assertTrue(queue.isDurable()); assertEquals("quorum", queue.getArguments().get("x-queue-type")); assertNotEquals("harbor.email.send.v1", queue.getName()); }
        var retry = queues.stream().filter(q -> q.getName().equals(MessagingConfig.DELIVERY_QUEUE + ".retry")).findFirst().orElseThrow();
        assertEquals(1000, retry.getArguments().get("x-message-ttl")); assertEquals("at-least-once", retry.getArguments().get("x-dead-letter-strategy"));
    }
    private Connection connection(Set<String> tables) throws Exception {
        var connection = mock(Connection.class); var metadata = mock(DatabaseMetaData.class);
        when(connection.getCatalog()).thenReturn("harbor_store"); when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getTables(eq("harbor_store"), eq("public"), anyString(), any())).thenAnswer(invocation -> {
            var result = mock(ResultSet.class); String name = invocation.getArgument(2);
            when(result.next()).thenReturn(name.equals("store_order") || name.equals("order_saga") || tables.contains(name)); return result;
        }); return connection;
    }
}
