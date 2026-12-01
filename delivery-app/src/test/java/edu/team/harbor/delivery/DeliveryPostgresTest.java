package edu.team.harbor.delivery;

import org.junit.jupiter.api.Tag;
import org.springframework.test.context.*;
import java.net.URI;

/** Runs the complete HTTP, transaction and concurrency suite against a disposable PostgreSQL database. */
@Tag("postgres")
class DeliveryPostgresTest extends DeliveryIntegrationTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        String url = required("DELIVERY_TEST_DB_URL");
        if (!url.startsWith("jdbc:postgresql://")) throw new IllegalStateException("Dedicated PostgreSQL URL required.");
        URI uri = URI.create(url.substring(5));
        if (!"/harbor_delivery_test".equals(uri.getPath()) || uri.getQuery() != null || uri.getUserInfo() != null) {
            throw new IllegalStateException("Refusing create-drop outside harbor_delivery_test.");
        }
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.datasource.username", () -> required("DELIVERY_TEST_DB_USERNAME"));
        properties.add("spring.datasource.password", () -> required("DELIVERY_TEST_DB_PASSWORD"));
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + name);
        return value;
    }
}
