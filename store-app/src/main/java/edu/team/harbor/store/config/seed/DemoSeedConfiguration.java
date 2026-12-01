package edu.team.harbor.store.config.seed;

import edu.team.harbor.store.auth.model.UserRole;
import org.slf4j.*;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

// Adapted from tutorial-8 LoadDatabase; opt-in and keyed inserts preserve existing data.
@Configuration
@ConditionalOnProperty(name = "harbor.demo-seed.enabled", havingValue = "true")
public class DemoSeedConfiguration {
    private static final Logger log = LoggerFactory.getLogger(DemoSeedConfiguration.class);
    @Bean
    CommandLineRunner demoSeed(FoundationSeedService seeds, PasswordEncoder encoder,
                              @Value("${harbor.demo-seed.password:}") String password) {
        return args -> {
            if (password == null || password.isBlank() || password.length() < 12
                    || password.getBytes(StandardCharsets.UTF_8).length > 72
                    || password.startsWith("<")) {
                throw new IllegalArgumentException("Set a local DEMO_PASSWORD (12+ characters, at most 72 UTF-8 bytes) before enabling demo seeding.");
            }
            var data = new FoundationSeedData();
            data.setUsers(List.of(
                    new UserSeedData("customer", encoder.encode(password), "customer@example.test", UserRole.CUSTOMER, "customer-account"),
                    new UserSeedData("customer2", encoder.encode(password), "customer2@example.test", UserRole.CUSTOMER, "customer2-account")));
            data.setProducts(List.of(
                    new ProductSeedData("HARBOR-MUG", "Harbor ceramic mug", new BigDecimal("12.50"), "AUD"),
                    new ProductSeedData("HARBOR-NOTEBOOK", "Harbor paper notebook", new BigDecimal("8.00"), "AUD")));
            data.setWarehouses(List.of(
                    new WarehouseSeedData(UUID.fromString("00000000-0000-4000-8000-00000000000a"), "WAREHOUSE-A", "http://127.0.0.1:8084"),
                    new WarehouseSeedData(UUID.fromString("00000000-0000-4000-8000-00000000000b"), "WAREHOUSE-B", "http://127.0.0.1:8085")));
            var result = seeds.seed(data);
            log.info("eventType=DEMO_SEED insertedUsers={} insertedProducts={} insertedWarehouses={}",
                    result.insertedUsers(), result.insertedProducts(), result.insertedWarehouses());
        };
    }
}
