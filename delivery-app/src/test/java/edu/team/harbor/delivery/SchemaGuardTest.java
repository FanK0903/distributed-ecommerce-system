package edu.team.harbor.delivery;

import edu.team.harbor.deliverybootstrap.DeliverySchemaInitializer;
import org.junit.jupiter.api.Test;
import java.sql.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SchemaGuardTest {
    @Test
    void wrongDatabaseIsRejectedBeforeMetadataInspection() throws Exception {
        var connection = mock(Connection.class);
        when(connection.getCatalog()).thenReturn("another_database");
        assertThatThrownBy(() -> DeliverySchemaInitializer.inspectSchema(connection, "harbor_delivery")).isInstanceOf(IllegalStateException.class);
        verify(connection, never()).getMetaData();
    }

    @Test
    void partialOrUnexpectedSchemaIsRejected() throws Exception {
        var connection = connection("unrelated_table");
        assertThatThrownBy(() -> DeliverySchemaInitializer.inspectSchema(connection, "harbor_delivery")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void emptyDatabaseCanBeInitialized() throws Exception {
        assertThat(DeliverySchemaInitializer.inspectSchema(connection(), "harbor_delivery")).isTrue();
    }

    @Test
    void completeSchemaIsValidatedWithoutCreatingOrDroppingTables() throws Exception {
        var connection = connection("delivery_plan", "delivery_control", "delivery_event", "delivery_policy", "delivery_policy_change", "delivery_publication_replay");
        assertThat(DeliverySchemaInitializer.inspectSchema(connection, "harbor_delivery")).isFalse();
    }

    private Connection connection(String... tables) throws Exception {
        var connection = mock(Connection.class);
        var metadata = mock(DatabaseMetaData.class);
        var result = mock(ResultSet.class);
        when(connection.getCatalog()).thenReturn("harbor_delivery");
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getTables(any(), any(), any(), any())).thenReturn(result);
        final int[] index = {-1};
        when(result.next()).thenAnswer(call -> ++index[0] < tables.length);
        when(result.getString("TABLE_NAME")).thenAnswer(call -> tables[index[0]]);
        return connection;
    }
}
