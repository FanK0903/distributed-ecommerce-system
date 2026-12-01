package edu.team.harbor.bankbootstrap;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

import java.sql.DriverManager;
import java.util.HashSet;
import java.util.Set;

// Explicit setup only: normal Bank startup validates the schema and never resets it.
public class BankSchemaInitializer {

    public static void main(String[] args) throws Exception {
        String mode;
        try (var connection = DriverManager.getConnection(
                System.getenv("DB_URL"), System.getenv("DB_USERNAME"), System.getenv("DB_PASSWORD"))) {
            String database = connection.getCatalog();
            if (!Set.of("harbor_bank", "harbor_bank_test").contains(database)
                    || !database.equals(System.getenv("BANK_SCHEMA_INIT_CONFIRM"))) {
                throw new IllegalStateException("Confirm the Bank database with BANK_SCHEMA_INIT_CONFIRM.");
            }
            Set<String> tables = new HashSet<>();
            try (var rows = connection.getMetaData().getTables(database, "public", "%",
                    new String[]{"TABLE", "VIEW", "MATERIALIZED VIEW", "FOREIGN TABLE", "PARTITIONED TABLE"})) {
                while (rows.next()) {
                    tables.add(rows.getString("TABLE_NAME"));
                }
            }
            if (tables.isEmpty()) {
                mode = "create-only";
            } else if (tables.equals(Set.of("bank_account", "bank_transaction"))) {
                mode = "validate";
            } else {
                throw new IllegalStateException("Unexpected Bank schema. No tables were changed.");
            }
        }

        try (var context = new SpringApplicationBuilder(PersistenceBootstrap.class)
                .web(WebApplicationType.NONE)
                .run("--spring.jpa.hibernate.ddl-auto=" + mode,
                        "--spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true")) {
            System.out.println("Bank schema ready. Existing data was preserved.");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("edu.team.harbor.bank.model")
    @EnableJpaRepositories("edu.team.harbor.bank.repository")
    public static class PersistenceBootstrap {
    }
}
