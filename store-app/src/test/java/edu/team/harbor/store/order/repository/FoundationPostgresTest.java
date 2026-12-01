package edu.team.harbor.store.order.repository;

import edu.team.harbor.store.auth.model.UserAccount;
import edu.team.harbor.store.auth.model.UserRole;
import edu.team.harbor.store.auth.repository.UserAccountRepository;
import edu.team.harbor.store.catalog.model.Product;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.config.PayloadFingerprint;
import edu.team.harbor.store.config.seed.*;
import edu.team.harbor.store.errors.StoreException;
import edu.team.harbor.store.order.model.*;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.RollbackException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("postgres")
@DataJpaTest(showSql = false, properties = {"spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({FoundationSeedService.class, FoundationPostgresTest.ValidationConfiguration.class})
class FoundationPostgresTest {
    @Autowired UserAccountRepository users;
    @Autowired ProductRepository products;
    @Autowired StoreOrderRepository orders;
    @Autowired OrderSagaRepository sagas;
    @Autowired OrderHistoryRepository history;
    @Autowired WarehouseRegistryRepository warehouses;
    @Autowired FoundationSeedService seedService;
    @Autowired EntityManagerFactory entityManagerFactory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        String url = System.getenv("STORE_TEST_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql:")
                || !"/harbor_store_p01_test".equals(URI.create(url.substring(5)).getPath())) {
            throw new IllegalStateException("PostgreSQL tests require the dedicated harbor_store_p01_test database.");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> System.getenv("STORE_TEST_DB_USERNAME"));
        registry.add("spring.datasource.password", () -> System.getenv("STORE_TEST_DB_PASSWORD"));
    }

    @Test
    void seedIsIdempotentAndPreservesExistingData() {
        var data = fixtureSeed();
        assertEquals(new FoundationSeedService.SeedResult(1, 1, 1), seedService.seed(data));
        data.getProducts().get(0).setUnitPrice(new BigDecimal("999.00"));
        assertEquals(new FoundationSeedService.SeedResult(0, 0, 0), seedService.seed(data));
        assertEquals(new BigDecimal("10.00"), products.findBySku(data.getProducts().get(0).getSku()).orElseThrow().getUnitPrice());
    }

    @Test
    void seedRejectsPlaintextPasswordsBeforePersistence() {
        var data = fixtureSeed();
        data.getUsers().get(0).setPasswordHash("plaintext-not-a-hash");
        assertThrows(jakarta.validation.ConstraintViolationException.class, () -> seedService.seed(data));
    }

    @Test
    void orderKeyIsScopedToUserAndQueriesRespectOwnership() {
        var a = user("a");
        var b = user("b");
        var product = product();
        var first = orders.saveAndFlush(order(a, product, "same-key"));
        orders.saveAndFlush(order(b, product, "same-key"));
        assertTrue(orders.findByIdAndCustomerId(first.getId(), a.getId()).isPresent());
        assertTrue(orders.findByIdAndCustomerId(first.getId(), b.getId()).isEmpty());
        assertThrows(DataIntegrityViolationException.class, () -> orders.saveAndFlush(order(a, product, "same-key")));
    }

    @Test
    void snapshotsSagaAndHistoryArePersistedWithoutWorkflowExecution() {
        var customer = user("snapshot");
        var product = product();
        var order = orders.saveAndFlush(order(customer, product, "snapshot-key"));
        sagas.saveAndFlush(new OrderSaga(order));
        history.saveAndFlush(new OrderHistory(order, null, OrderStatus.PROCESSING, "ORDER_RECEIVED", "test-order"));
        product.setUnitPrice(new BigDecimal("40.00"));
        products.saveAndFlush(product);
        assertEquals(new BigDecimal("20.00"), order.getTotalAmount());
        assertEquals(SagaStep.RESERVING, sagas.findByOrderId(order.getId()).orElseThrow().getStep());
        assertEquals(1, history.findByOrderIdOrderByCreatedAtAsc(order.getId()).size());
        assertNotNull(order.getCreatedAt());
        assertThrows(DataIntegrityViolationException.class, () -> sagas.saveAndFlush(new OrderSaga(order)));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void optimisticVersionRejectsAStaleWriter() {
        var product = products.saveAndFlush(productUnsaved());
        try (var first = entityManagerFactory.createEntityManager(); var second = entityManagerFactory.createEntityManager()) {
            first.getTransaction().begin();
            second.getTransaction().begin();
            var a = first.find(Product.class, product.getId());
            var b = second.find(Product.class, product.getId());
            a.setName("new value");
            first.getTransaction().commit();
            b.setName("stale value");
            assertThrows(RollbackException.class, () -> second.getTransaction().commit());
        } finally {
            products.deleteById(product.getId());
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void conflictingSeedRollsBackEarlierInsertsInTheSameServiceTransaction() {
        var data = fixtureSeed();
        var warehouse = data.getWarehouses().get(0);
        var existing = warehouses.saveAndFlush(new WarehouseRegistry(UUID.randomUUID(), warehouse.getCode(), "http://localhost:8084"));
        try {
            assertThrows(StoreException.class, () -> seedService.seed(data));
            assertFalse(users.existsByUsername(data.getUsers().get(0).getUsername()));
            assertTrue(products.findBySku(data.getProducts().get(0).getSku()).isEmpty());
        } finally {
            warehouses.deleteById(existing.getId());
        }
    }

    private UserAccount user(String prefix) {
        return users.saveAndFlush(new UserAccount(prefix + UUID.randomUUID(), hash(), "customer@example.invalid", UserRole.CUSTOMER, "bank-ref"));
    }
    private Product product() { return products.saveAndFlush(productUnsaved()); }
    private Product productUnsaved() { return new Product("sku-" + UUID.randomUUID(), "Test product", new BigDecimal("10.00"), "AUD"); }
    private String hash() { return new BCryptPasswordEncoder(4).encode("test-only-password"); }
    private StoreOrder order(UserAccount user, Product product, String key) {
        return new StoreOrder(user, product, 2, key, PayloadFingerprint.sha256(key.getBytes(StandardCharsets.UTF_8)), "customer@example.invalid", "Test address");
    }
    private FoundationSeedData fixtureSeed() {
        var data = new FoundationSeedData();
        data.setUsers(List.of(new UserSeedData("seed-" + UUID.randomUUID(), hash(), "customer@example.invalid", UserRole.CUSTOMER, "bank-ref")));
        data.setProducts(List.of(new ProductSeedData("seed-" + UUID.randomUUID(), "Seed product", new BigDecimal("10.00"), "AUD")));
        data.setWarehouses(List.of(new WarehouseSeedData(UUID.randomUUID(), "seed-" + UUID.randomUUID(), "http://localhost:8084")));
        return data;
    }
    @TestConfiguration
    static class ValidationConfiguration {
        @Bean
        LocalValidatorFactoryBean validator() { return new LocalValidatorFactoryBean(); }
    }
}
