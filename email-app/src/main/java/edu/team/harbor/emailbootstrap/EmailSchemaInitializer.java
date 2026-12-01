package edu.team.harbor.emailbootstrap;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import java.sql.*;
import java.util.*;

// Adapted from StoreSchemaInitializer; no ordinary application startup can invoke it.
public final class EmailSchemaInitializer {
    public static final Set<String> TABLES = Set.of("email_notification", "email_inbox", "email_outbox", "email_failure", "email_maintenance_action");
    public static void main(String[] args) throws Exception {
        String mode;
        try (var connection = DriverManager.getConnection(required("DB_URL"), required("DB_USERNAME"), required("DB_PASSWORD"))) {
            mode = verifySchema(connection, required("EMAIL_SCHEMA_INIT_CONFIRM"));
        }
        try (var context = new SpringApplicationBuilder(PersistenceBootstrap.class).web(WebApplicationType.NONE)
                .run("--spring.jpa.hibernate.ddl-auto=" + mode, "--spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true",
                        "--management.endpoint.health.group.readiness.include=readinessState,db")) {
            System.out.println("Email schema " + (mode.equals("validate") ? "validated; existing data preserved." : "initialized without dropping data."));
        }
    }
    public static String verifySchema(Connection connection, String confirmation) throws SQLException {
        if (!Set.of("harbor_email", "harbor_email_test", "harbor_email_broker_test").contains(confirmation)
                || !confirmation.equals(connection.getCatalog())) throw new IllegalStateException("Exact Email database confirmation is required.");
        Set<String> tables = new HashSet<>();
        // PostgreSQL includes indexes in getTables when the type filter is null.
        String[] relationTypes = {"TABLE", "VIEW", "MATERIALIZED VIEW", "FOREIGN TABLE", "PARTITIONED TABLE"};
        try (var rows = connection.getMetaData().getTables(connection.getCatalog(), "public", "%", relationTypes)) {
            while (rows.next()) tables.add(rows.getString("TABLE_NAME"));
        }
        if (tables.isEmpty()) return "create-only";
        if (!tables.equals(TABLES)) throw new IllegalStateException("Refusing partial or unexpected Email schema; no data changed.");
        return "validate";
    }
    private static String required(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing environment variable: " + name);
        return value;
    }
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = RabbitAutoConfiguration.class)
    @EntityScan("edu.team.harbor.email")
    @EnableJpaRepositories("edu.team.harbor.email")
    public static class PersistenceBootstrap { }
}
