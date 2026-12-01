package edu.team.harbor.warehousebootstrap;

import edu.team.harbor.warehouse.model.StockItem;
import edu.team.harbor.warehouse.repository.StockItemRepository;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import java.sql.*;
import java.util.*;

/** Explicit maintenance entry point; ordinary Warehouse startup always validates the schema. */
public final class WarehouseSchemaInitializer {
    private static final Set<String> TABLES = Set.of("stock_item", "stock_reservation", "stock_movement");

    private WarehouseSchemaInitializer() {
    }

    public static void main(String[] args) throws Exception {
        String databaseName = required("WAREHOUSE_SCHEMA_INIT_CONFIRM");
        String url = required("DB_URL");
        boolean empty;
        try (Connection connection = DriverManager.getConnection(url, required("DB_USERNAME"), required("DB_PASSWORD"))) {
            empty = inspectSchema(connection, databaseName);
        }

        String ddl = empty ? "create-only" : "validate";
        try (var context = new SpringApplicationBuilder(PersistenceBootstrap.class)
                .web(WebApplicationType.NONE).profiles("schema-init")
                .run("--spring.jpa.hibernate.ddl-auto=" + ddl,
                        "--spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true")) {
            StockItemRepository stocks = context.getBean(StockItemRepository.class);
            UUID warehouseId = UUID.fromString(required("WAREHOUSE_ID"));
            List<Seed> seeds = new ArrayList<>();
            seeds.add(requiredSeed("MUG"));
            optionalSeed("NOTEBOOK").ifPresent(seeds::add);
            if (empty) {
                stocks.saveAll(seeds.stream()
                        .map(seed -> new StockItem(warehouseId, seed.productId(), seed.sku(), seed.onHand()))
                        .toList());
                System.out.println("Warehouse schema and inventory initialized without deleting existing data.");
            } else {
                seeds.forEach(seed -> verify(stocks, warehouseId, seed));
                if (stocks.count() != seeds.size()) {
                    throw new IllegalStateException("Existing inventory contains unexpected rows.");
                }
                System.out.println("Existing Warehouse schema and inventory match the requested initialization.");
            }
        }
    }

    static boolean inspectSchema(Connection connection, String confirmation) throws Exception {
        if (!connection.getCatalog().equals(confirmation)
                || !Set.of("harbor_warehouse_a", "harbor_warehouse_b").contains(confirmation)) {
            throw new IllegalStateException("The explicit Warehouse database confirmation does not match.");
        }
        Set<String> existing = new HashSet<>();
        try (ResultSet tables = connection.getMetaData().getTables(connection.getCatalog(), "public", "%", new String[]{"TABLE"})) {
            while (tables.next()) existing.add(tables.getString("TABLE_NAME"));
        }
        if (existing.isEmpty()) return true;
        if (!existing.equals(TABLES)) throw new IllegalStateException("Refusing initialization: Warehouse schema is partial or contains unexpected tables.");
        return false;
    }

    private static Seed requiredSeed(String prefix) {
        return new Seed(required(prefix + "_SKU"), UUID.fromString(required(prefix + "_PRODUCT_ID")),
                Integer.parseInt(required(prefix + "_ON_HAND")));
    }

    private static Optional<Seed> optionalSeed(String prefix) {
        String productId = System.getenv(prefix + "_PRODUCT_ID");
        if (productId == null || productId.isBlank()) return Optional.empty();
        return Optional.of(new Seed(required(prefix + "_SKU"), UUID.fromString(productId),
                Integer.parseInt(required(prefix + "_ON_HAND"))));
    }

    private static void verify(StockItemRepository stocks, UUID warehouseId, Seed seed) {
        StockItem item = stocks.findByWarehouseIdAndSku(warehouseId, seed.sku())
                .orElseThrow(() -> new IllegalStateException("Existing inventory does not match requested SKU: " + seed.sku()));
        if (!item.getProductId().equals(seed.productId()) || item.getOnHand() != seed.onHand() || item.getReserved() != 0) {
            throw new IllegalStateException("Existing inventory differs for SKU: " + seed.sku());
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing environment variable: " + name);
        return value;
    }

    private record Seed(String sku, UUID productId, int onHand) {
        private Seed {
            if (sku.length() > 100 || onHand < 0) throw new IllegalArgumentException("Invalid inventory seed.");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("edu.team.harbor.warehouse.model")
    @EnableJpaRepositories("edu.team.harbor.warehouse.repository")
    public static class PersistenceBootstrap {
    }
}
