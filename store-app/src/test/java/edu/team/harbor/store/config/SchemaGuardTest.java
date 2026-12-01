package edu.team.harbor.store.config;

import edu.team.harbor.bootstrap.StoreSchemaInitializer;
import org.junit.jupiter.api.Test;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SchemaGuardTest {
    @Test
    void rejectsWrongDatabaseBeforeInspectingOrChangingSchema() throws Exception {
        var connection = mock(Connection.class);
        when(connection.getCatalog()).thenReturn("harbor_bank");
        assertThrows(IllegalStateException.class, () -> StoreSchemaInitializer.verifyEmptySchema(connection, "harbor_store"));
        verify(connection, never()).createStatement();
        verify(connection, never()).getMetaData();
    }

    @Test
    void rejectsExistingObjectsInsteadOfDroppingThem() throws Exception {
        var connection = mock(Connection.class);
        var metadata = mock(DatabaseMetaData.class);
        var objects = mock(ResultSet.class);
        when(connection.getCatalog()).thenReturn("harbor_store");
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getTables("harbor_store", "public", "%", null)).thenReturn(objects);
        when(objects.next()).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> StoreSchemaInitializer.verifyEmptySchema(connection, "harbor_store"));
        verify(connection, never()).createStatement();
    }
}
