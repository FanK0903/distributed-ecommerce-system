package edu.team.harbor.warehouse;

import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("postgres")
class InventoryChallengePostgresTest extends InventoryChallengeTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        WarehousePostgresTest.database(properties);
    }
}
