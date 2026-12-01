package edu.team.harbor.bank;

import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("postgres")
class BankBoundaryChallengePostgresTest extends BankBoundaryChallengeTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        BankPostgresTest.database(properties);
    }
}
