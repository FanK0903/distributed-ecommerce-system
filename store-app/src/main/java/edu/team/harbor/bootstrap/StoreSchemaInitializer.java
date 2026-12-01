package edu.team.harbor.bootstrap;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.autoconfigure.session.SessionAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

import java.sql.DriverManager;
import java.sql.Connection;
import java.util.Arrays;

/** Explicit maintenance entry point; ordinary Store startup always validates the schema. */
public final class StoreSchemaInitializer {
    private StoreSchemaInitializer() {
    }

    public static void main(String[] args) throws Exception {
        String databaseName = requiredEnvironment("STORE_SCHEMA_INIT_CONFIRM");
        String url = requiredEnvironment("DB_URL");
        try (Connection connection = DriverManager.getConnection(url,
                requiredEnvironment("DB_USERNAME"), requiredEnvironment("DB_PASSWORD"))) {
            verifyEmptySchema(connection, databaseName);
        }
        // Command-line values override the ordinary application.properties validate setting.
        try (var context = new SpringApplicationBuilder(PersistenceBootstrap.class)
                .web(WebApplicationType.NONE).profiles("schema-init")
                .run("--spring.jpa.hibernate.ddl-auto=create-only",
                        "--spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true",
                        "--spring.autoconfigure.exclude=" + String.join(",", Arrays.asList(
                                SessionAutoConfiguration.class.getName(), RabbitAutoConfiguration.class.getName(),
                                SecurityAutoConfiguration.class.getName(), UserDetailsServiceAutoConfiguration.class.getName())),
                        "--management.endpoint.health.group.readiness.include=readinessState,db")) {
            System.out.println("Store schema initialized without deleting existing data.");
        }
    }

    public static void verifyEmptySchema(Connection connection, String confirmation) throws Exception {
        if (!connection.getCatalog().equals(confirmation) || !confirmation.startsWith("harbor_store")) {
            throw new IllegalStateException("The explicit Store database confirmation does not match.");
        }
        try (var tables = connection.getMetaData().getTables(connection.getCatalog(), "public", "%", null)) {
            if (tables.next()) throw new IllegalStateException("Refusing initialization: public schema is not empty.");
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing environment variable: " + name);
        return value;
    }

    // Outside Store's component-scan package; never changes normal application configuration.
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {RabbitAutoConfiguration.class, SessionAutoConfiguration.class,
            SecurityAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class})
    @EntityScan("edu.team.harbor.store")
    @EnableJpaRepositories("edu.team.harbor.store")
    public static class PersistenceBootstrap {
    }
}
