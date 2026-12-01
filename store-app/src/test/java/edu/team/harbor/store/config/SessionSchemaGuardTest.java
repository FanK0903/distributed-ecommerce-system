package edu.team.harbor.store.config;

import edu.team.harbor.bootstrap.SessionSchemaInitializer;
import org.junit.jupiter.api.Test;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SessionSchemaGuardTest {
    @Test
    void wrongConfirmationStopsBeforeSchemaAccess() throws Exception {
        var connection = mock(Connection.class);
        when(connection.getCatalog()).thenReturn("harbor_store");
        assertThrows(IllegalStateException.class, () -> SessionSchemaInitializer.initialize(connection, "another_database"));
        verify(connection, never()).getMetaData();
        verify(connection, never()).createStatement();
    }

    @Test
    void existingSessionTablesExecuteNoDdl() throws Exception {
        var connection = connection(true, true);
        SessionSchemaInitializer.initialize(connection, "harbor_store");
        verify(connection, never()).setAutoCommit(false);
        verify(connection, never()).createStatement();
    }

    @Test
    void partialSchemaIsRefusedWithoutChangingBusinessTables() throws Exception {
        var connection = connection(true, false);
        assertThrows(IllegalStateException.class, () -> SessionSchemaInitializer.initialize(connection, "harbor_store"));
        verify(connection, never()).createStatement();
    }

    private Connection connection(boolean sessions, boolean attributes) throws Exception {
        var connection = mock(Connection.class);
        var metadata = mock(DatabaseMetaData.class);
        when(connection.getCatalog()).thenReturn("harbor_store");
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getTables(eq("harbor_store"), eq("public"), anyString(), any())).thenAnswer(invocation -> {
            var result = mock(ResultSet.class);
            when(result.next()).thenReturn(invocation.getArgument(2).equals("spring_session") ? sessions : attributes);
            return result;
        });
        return connection;
    }
}
