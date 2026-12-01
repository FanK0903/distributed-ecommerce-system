package edu.team.harbor.deliverybootstrap;

import edu.team.harbor.delivery.model.SimulationPolicy;
import edu.team.harbor.delivery.repository.SimulationPolicyRepository;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import java.sql.*;
import java.util.*;

/** Explicit empty-schema initialization; application startup only validates. */
public final class DeliverySchemaInitializer {
    private static final Set<String> TABLES = Set.of("delivery_plan", "delivery_control", "delivery_event",
            "delivery_policy", "delivery_policy_change", "delivery_publication_replay");

    private DeliverySchemaInitializer() {
    }

    public static void main(String[] args) throws Exception {
        String database = required("DELIVERY_SCHEMA_INIT_CONFIRM");
        var initialPolicy = new SimulationPolicy();
        initialPolicy.setStageDelayMs(Long.parseLong(System.getenv().getOrDefault("DELIVERY_STAGE_DELAY_MS", "5000")));
        initialPolicy.setLossProbability(Double.parseDouble(System.getenv().getOrDefault("DELIVERY_LOSS_PROBABILITY", "0.05")));
        if (initialPolicy.getStageDelayMs() < 1 || initialPolicy.getStageDelayMs() > 3600000
                || !Double.isFinite(initialPolicy.getLossProbability()) || initialPolicy.getLossProbability() < 0 || initialPolicy.getLossProbability() > 1) {
            throw new IllegalArgumentException("Invalid initial simulation policy.");
        }
        boolean empty;
        try (var connection = DriverManager.getConnection(required("DB_URL"), required("DB_USERNAME"), required("DB_PASSWORD"))) {
            empty = inspectSchema(connection, database);
        }
        try (var context = new SpringApplicationBuilder(PersistenceBootstrap.class).web(WebApplicationType.NONE)
                .profiles("schema-init").run("--spring.jpa.hibernate.ddl-auto=" + (empty ? "create-only" : "validate"),
                        "--spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true",
                        "--management.endpoint.health.group.readiness.include=readinessState,db")) {
            var policies = context.getBean(SimulationPolicyRepository.class);
            if (empty) {
                policies.saveAndFlush(initialPolicy);
            } else if (policies.count() != 1 || !policies.existsById(1)) {
                throw new IllegalStateException("Existing policy is incomplete; refusing to overwrite it.");
            }
            System.out.println("Delivery schema and policy are ready; no existing data was reset.");
        }
    }

    public static boolean inspectSchema(Connection connection, String confirmation) throws SQLException {
        if (!Set.of("harbor_delivery", "harbor_delivery_runtime_test").contains(confirmation) || !confirmation.equals(connection.getCatalog())) {
            throw new IllegalStateException("Delivery database confirmation does not match.");
        }
        Set<String> tables = new HashSet<>();
        String[] types = {"TABLE", "VIEW", "MATERIALIZED VIEW", "FOREIGN TABLE", "PARTITIONED TABLE"};
        try (var result = connection.getMetaData().getTables(connection.getCatalog(), "public", "%", types)) {
            while (result.next()) tables.add(result.getString("TABLE_NAME"));
        }
        if (tables.isEmpty()) return true;
        if (!tables.equals(TABLES)) throw new IllegalStateException("Refusing a partial or unrelated schema.");
        return false;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + name);
        return value;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = RabbitAutoConfiguration.class)
    @EntityScan("edu.team.harbor.delivery.model")
    @EnableJpaRepositories("edu.team.harbor.delivery.repository")
    public static class PersistenceBootstrap {
    }
}
