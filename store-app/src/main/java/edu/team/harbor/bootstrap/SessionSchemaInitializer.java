package edu.team.harbor.bootstrap;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.sql.*;

public class SessionSchemaInitializer {
    public static void main(String[] args) throws Exception {
        try (Connection connection = DriverManager.getConnection(System.getenv("DB_URL"), System.getenv("DB_USERNAME"), System.getenv("DB_PASSWORD"))) {
            initialize(connection, System.getenv("STORE_SESSION_INIT_CONFIRM"));
        }
    }

    public static void initialize(Connection connection, String confirmation) throws SQLException {
        String database = connection.getCatalog();
        if (database == null || !database.startsWith("harbor_store") || !database.equals(confirmation)) {
            throw new IllegalStateException("Explicit confirmation of a Store database is required.");
        }
        boolean sessions = exists(connection, "spring_session");
        boolean attributes = exists(connection, "spring_session_attributes");
        if (sessions && attributes) {
            System.out.println("Session tables already exist; no DDL executed.");
            return;
        }
        if (sessions || attributes) throw new IllegalStateException("Partial Session schema requires manual repair; no DDL executed.");
        connection.setAutoCommit(false);
        try {
            new ResourceDatabasePopulator(new ClassPathResource("org/springframework/session/jdbc/schema-postgresql.sql")).populate(connection);
            connection.commit();
            System.out.println("Created JDBC Session tables; existing business tables were preserved.");
        } catch (RuntimeException | SQLException exception) {
            connection.rollback();
            throw exception;
        }
    }

    private static boolean exists(Connection connection, String table) throws SQLException {
        try (ResultSet tables = connection.getMetaData().getTables(connection.getCatalog(), "public", table, new String[]{"TABLE"})) {
            return tables.next();
        }
    }
}
