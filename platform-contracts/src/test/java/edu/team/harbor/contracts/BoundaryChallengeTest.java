package edu.team.harbor.contracts;

import jakarta.validation.*;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Independent contract boundaries from O/W/B/D; no application or middleware startup. */
@Tag("challenge")
class BoundaryChallengeTest {
    static ValidatorFactory factory;
    static Validator validator;
    @BeforeAll static void open() {
        factory = Validation.byDefaultProvider().configure()
                .messageInterpolator(new ParameterMessageInterpolator()).buildValidatorFactory();
        validator = factory.getValidator();
    }
    @AfterAll static void close() { factory.close(); }

    @ParameterizedTest(name = "O04/O05 amount={0}, valid={1}")
    @CsvSource({"0.00,true", "0.01,true", "999999999999999999.99,true",
            "1000000000000000000.00,false", "-0.01,false", "1.001,false"})
    void moneyHasExactRepresentableBoundaries(String amount, boolean valid) {
        assertEquals(valid, validator.validate(new Money(new BigDecimal(amount), "AUD")).isEmpty());
    }

    @ParameterizedTest(name = "B14 currency={0}")
    @ValueSource(strings = {"aud", "AU", "AUDD", "123", " AU", ""})
    void malformedCurrenciesAreRejected(String currency) {
        assertFalse(validator.validate(new Money(BigDecimal.ONE, currency)).isEmpty());
    }

    @ParameterizedTest(name = "W16 onHand={0}, reserved={1}, available={2}")
    @CsvSource({"0,0,0,true", "2147483647,2147483647,0,true",
            "2147483647,0,2147483647,true", "4,5,0,false", "4,2,4,false", "-1,0,0,false"})
    void inventoryInvariantsDoNotDependOnSmallDemoNumbers(int hand, int reserved, int available, boolean valid) {
        var stock = new StockSnapshot(UUID.randomUUID(), UUID.randomUUID(), hand, reserved, available, 0);
        assertEquals(valid, validator.validate(stock).isEmpty());
    }

    @ParameterizedTest(name = "D08 corrupt allocation={0}")
    @ValueSource(strings = {"short", "excess", "duplicate-warehouse", "wrong-product", "zero", "empty"})
    void deliveryMustDescribeACompleteSingleProductOrder(String corruption) {
        UUID product = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        var pickups = new ArrayList<>(List.of(new PickupAllocation(a, product, 4, "a"), new PickupAllocation(b, product, 7, "b")));
        switch (corruption) {
            case "short" -> pickups.get(1).setQuantity(6);
            case "excess" -> pickups.get(1).setQuantity(8);
            case "duplicate-warehouse" -> pickups.get(1).setWarehouseId(a);
            case "wrong-product" -> pickups.get(1).setProductId(UUID.randomUUID());
            case "zero" -> pickups.get(0).setQuantity(0);
            case "empty" -> pickups.clear();
            default -> throw new AssertionError(corruption);
        }
        var request = new DeliveryRequest(UUID.randomUUID(), UUID.randomUUID(), product, 11, pickups,
                new DeliveryAddress("1 University Ave", "Sydney", "2006", "AU"), "customer@example.test");
        assertFalse(validator.validate(request).isEmpty());
    }

    @Test @DisplayName("D08: allocation sum uses wide arithmetic")
    void largeAllocationCannotWrapIntoAValidSmallQuantity() {
        UUID product = UUID.randomUUID();
        var pickups = List.of(new PickupAllocation(UUID.randomUUID(), product, Integer.MAX_VALUE, "a"),
                new PickupAllocation(UUID.randomUUID(), product, Integer.MAX_VALUE, "b"),
                new PickupAllocation(UUID.randomUUID(), product, 3, "c"));
        var request = new DeliveryRequest(UUID.randomUUID(), UUID.randomUUID(), product, 1, pickups,
                new DeliveryAddress("1 University Ave", "Sydney", "2006", "AU"), "customer@example.test");
        assertFalse(validator.validate(request).isEmpty(), "Wrapped int sum must not prove complete fulfilment.");
    }
}
