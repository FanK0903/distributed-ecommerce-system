package edu.team.harbor.warehouse;

import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.URI;

@Tag("postgres")
class WarehousePostgresTest extends WarehouseComponentTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        String url = System.getenv("WAREHOUSE_REPAIR_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql://")) throw new IllegalStateException("Explicit test database required.");
        var uri = URI.create(url.substring(5));
        if (!"127.0.0.1".equals(uri.getHost()) || uri.getPort() != 5433 || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null || !"/harbor_warehouse_repair_test".equals(uri.getPath())) throw new IllegalStateException("Unsafe test database URL.");
        try (var connection = java.sql.DriverManager.getConnection(url, System.getenv("WAREHOUSE_REPAIR_DB_USERNAME"), System.getenv("WAREHOUSE_REPAIR_DB_PASSWORD"))) {
            if (!"harbor_warehouse_repair_test".equals(connection.getCatalog())) throw new IllegalStateException("Actual database differs from confirmation.");
        } catch (java.sql.SQLException failure) { throw new IllegalStateException("Cannot verify isolated test database.", failure); }
        p.add("spring.datasource.url", () -> url);
        p.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        p.add("spring.datasource.username", () -> System.getenv("WAREHOUSE_REPAIR_DB_USERNAME"));
        p.add("spring.datasource.password", () -> System.getenv("WAREHOUSE_REPAIR_DB_PASSWORD"));
    }
}
