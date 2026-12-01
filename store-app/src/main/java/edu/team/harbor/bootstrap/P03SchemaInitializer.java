package edu.team.harbor.bootstrap;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.sql.*;
import java.util.List;

public class P03SchemaInitializer {
    public static final List<String> TABLES = List.of("external_operation", "operation_attempt", "outbox_message", "inbox_message", "notification_record", "delivery_event_record", "message_failure");
    public static void main(String[] args) throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("DB_URL"), System.getenv("DB_USERNAME"), System.getenv("DB_PASSWORD"))) {
            initialize(connection, System.getenv("STORE_P03_INIT_CONFIRM"));
        }
    }
    public static void initialize(Connection connection, String confirmation) throws SQLException {
        if (confirmation == null || !confirmation.startsWith("harbor_store") || !confirmation.equals(connection.getCatalog())) throw new IllegalStateException("Explicit Store database confirmation is required.");
        if (!exists(connection, "store_order") || !exists(connection, "order_saga")) throw new IllegalStateException("Initialize the business foundation schema first.");
        int present = 0; for (String table : TABLES) if (exists(connection, table)) present++;
        if (present == TABLES.size()) { System.out.println("P03 tables already exist; no DDL executed."); return; }
        if (present != 0) throw new IllegalStateException("Partial P03 schema requires reviewed repair; no DDL executed.");
        connection.setAutoCommit(false); connection.setSchema("public");
        try {
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/p03.sql")).populate(connection);
            connection.commit(); System.out.println("P03 tables added; existing business and Session data preserved.");
        } catch (RuntimeException | SQLException exception) { connection.rollback(); throw exception; }
    }
    private static boolean exists(Connection connection, String table) throws SQLException {
        try (var tables = connection.getMetaData().getTables(connection.getCatalog(), "public", table, new String[]{"TABLE"})) { return tables.next(); }
    }
}
