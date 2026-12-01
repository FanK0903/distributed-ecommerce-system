package edu.team.harbor.store.p06;

import edu.team.harbor.bootstrap.P06SchemaInitializer;
import org.junit.jupiter.api.Test;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SchemaGuardTest {
    @Test void wrongDatabaseConfirmationIsRejectedBeforeMetadataOrDdl() throws Exception {
        var connection=mock(Connection.class);when(connection.getCatalog()).thenReturn("harbor_store");
        assertThrows(IllegalStateException.class,()->P06SchemaInitializer.initialize(connection,"harbor_bank"));
        verify(connection,never()).getMetaData();verify(connection,never()).createStatement();
    }
    @Test void missingFoundationCannotCreateAnAuditTable() throws Exception {
        var connection=mock(Connection.class);var metadata=mock(DatabaseMetaData.class);var tables=mock(ResultSet.class);
        when(connection.getCatalog()).thenReturn("harbor_store");when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getTables(anyString(),eq("public"),anyString(),any())).thenReturn(tables);when(tables.next()).thenReturn(false);
        assertThrows(IllegalStateException.class,()->P06SchemaInitializer.initialize(connection,"harbor_store"));verify(connection,never()).createStatement();
    }
}
