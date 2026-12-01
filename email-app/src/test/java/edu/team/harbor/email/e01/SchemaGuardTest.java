package edu.team.harbor.email.e01;
import edu.team.harbor.emailbootstrap.EmailSchemaInitializer;
import org.junit.jupiter.api.Test;
import java.sql.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
class SchemaGuardTest {
    @Test void rejectsOtherDatabasesAndMismatchedConfirmation() throws Exception {
        Connection c = mock(Connection.class); when(c.getCatalog()).thenReturn("harbor_store");
        assertThrows(IllegalStateException.class, () -> EmailSchemaInitializer.verifySchema(c,"harbor_email"));
        when(c.getCatalog()).thenReturn("harbor_email_unchecked_test");
        assertThrows(IllegalStateException.class, () -> EmailSchemaInitializer.verifySchema(c,"harbor_email_unchecked_test"));
        verify(c, never()).getMetaData();
    }
    @Test void initializesOnlyEmptyAndValidatesCompleteSchema() throws Exception {
        Connection c = mock(Connection.class); DatabaseMetaData meta = mock(DatabaseMetaData.class); ResultSet rows = mock(ResultSet.class);
        when(c.getCatalog()).thenReturn("harbor_email"); when(c.getMetaData()).thenReturn(meta); when(meta.getTables(anyString(),eq("public"),eq("%"),any(String[].class))).thenReturn(rows);
        when(rows.next()).thenReturn(false); assertEquals("create-only",EmailSchemaInitializer.verifySchema(c,"harbor_email"));
        when(rows.next()).thenReturn(true,true,true,true,true,false);
        when(rows.getString("TABLE_NAME")).thenReturn("email_notification","email_inbox","email_outbox","email_failure","email_maintenance_action");
        assertEquals("validate", EmailSchemaInitializer.verifySchema(c,"harbor_email"));
        when(rows.next()).thenReturn(true,false); when(rows.getString("TABLE_NAME")).thenReturn("email_notification");
        assertThrows(IllegalStateException.class, () -> EmailSchemaInitializer.verifySchema(c,"harbor_email"));
    }
}
