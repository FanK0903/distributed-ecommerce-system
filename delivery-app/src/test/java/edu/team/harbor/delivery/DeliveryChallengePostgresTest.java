package edu.team.harbor.delivery;

import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("postgres")
class DeliveryChallengePostgresTest extends DeliveryChallengeTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        String url = System.getenv("DELIVERY_TEST_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql://")) throw new IllegalStateException("Explicit isolated database required.");
        var uri = java.net.URI.create(url.substring(5));
        if (!"127.0.0.1".equals(uri.getHost()) || uri.getPort() != 5433 || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null || !"/harbor_delivery_test".equals(uri.getPath()))
            throw new IllegalStateException("Refusing unsafe challenge database.");
        try (var connection = java.sql.DriverManager.getConnection(url, System.getenv("DELIVERY_TEST_DB_USERNAME"), System.getenv("DELIVERY_TEST_DB_PASSWORD"))) {
            if (!"harbor_delivery_test".equals(connection.getCatalog())) throw new IllegalStateException("Actual catalog mismatch.");
        } catch (java.sql.SQLException exception) { throw new IllegalStateException("Cannot verify test database.", exception); }
        DeliveryPostgresTest.database(properties);
    }
}
