package edu.team.harbor.store.challenge;

import edu.team.harbor.store.order.dto.CreateOrderRequest;
import edu.team.harbor.store.order.service.WarehouseAllocationService;
import jakarta.validation.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("challenge")
class OrderBoundaryChallengeTest {
    static ValidatorFactory factory;
    static Validator validator;
    final WarehouseAllocationService allocator = new WarehouseAllocationService();
    static final UUID A = new UUID(0, 1), B = new UUID(0, 2);
    @BeforeAll static void open() { factory = Validation.buildDefaultValidatorFactory(); validator = factory.getValidator(); }
    @AfterAll static void close() { factory.close(); }
    CreateOrderRequest request() {
        var request = new CreateOrderRequest(UUID.randomUUID(), 1, "customer@example.test", "1 University Avenue");
        request.setCity("Sydney"); request.setPostalCode("2006"); request.setCountryCode("AU"); return request;
    }

    @ParameterizedTest(name = "W01-W05 quantity={0}")
    @ValueSource(ints = {1, 4, 5, 7, 8, 11, 12, Integer.MAX_VALUE})
    void allocationChecksCompleteQuantityWithoutRequiringAParticularWarehouse(int quantity) {
        var allocation = allocator.allocate(quantity, Map.of(A, 4, B, 7));
        if (quantity > 11) { assertTrue(allocation.isEmpty()); return; }
        assertEquals(quantity, allocation.values().stream().mapToLong(Integer::longValue).sum());
        allocation.forEach((id, count) -> { assertTrue(count > 0); assertTrue(count <= (id.equals(A) ? 4 : 7)); });
    }

    @ParameterizedTest(name = "X08 identity swap q={0}")
    @ValueSource(ints = {1, 4, 7, 8, 11, 12})
    void swappingWarehousesPreservesFulfilmentAndTotal(int quantity) {
        var first = allocator.allocate(quantity, Map.of(A, 4, B, 7));
        var swapped = allocator.allocate(quantity, Map.of(A, 7, B, 4));
        assertEquals(first.isEmpty(), swapped.isEmpty());
        assertEquals(first.values().stream().mapToLong(Integer::longValue).sum(), swapped.values().stream().mapToLong(Integer::longValue).sum());
    }

    @ParameterizedTest(name = "X09 monotone supply q={0}")
    @ValueSource(ints = {1, 4, 7, 8, 11})
    void increasingSupplyCannotTurnASatisfiableOrderIntoShortage(int quantity) {
        assertFalse(allocator.allocate(quantity, Map.of(A, 4, B, 7)).isEmpty());
        assertFalse(allocator.allocate(quantity, Map.of(A, 4, B, Integer.MAX_VALUE)).isEmpty());
    }

    @Test void w16CombinedLargeStocksDoNotNeedAnOverflowingIntTotal() {
        var result = allocator.allocate(Integer.MAX_VALUE, Map.of(A, Integer.MAX_VALUE - 1, B, 10));
        assertEquals(Integer.MAX_VALUE, result.values().stream().mapToLong(Integer::longValue).sum());
    }

    @ParameterizedTest @NullSource @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void o02InvalidQuantitiesAreRejected(Integer quantity) {
        var request = request(); request.setQuantity(quantity); assertFalse(validator.validate(request).isEmpty());
    }

    @ParameterizedTest @ValueSource(ints = {1, Integer.MAX_VALUE})
    void o03PositiveRepresentableQuantitiesAreNotArtificiallyLimited(Integer quantity) {
        var request = request(); request.setQuantity(quantity); assertTrue(validator.validate(request).isEmpty());
    }

    @ParameterizedTest(name = "O10 structured address length={0}")
    @CsvSource({"254,true", "255,true", "256,false", "1000,false", "1001,false"})
    void structuredAddressBoundaryMatchesDeliveryContract(int length, boolean valid) {
        var request = request(); request.setDeliveryAddress("a".repeat(length));
        assertEquals(valid, validator.validate(request).isEmpty());
    }

    @ParameterizedTest(name = "O11 incomplete field={0}")
    @ValueSource(strings = {"city-null", "city-blank", "postal-null", "postal-blank", "country-null", "country-lower", "country-long"})
    void incompleteStructuredAddressesCannotEscapeValidation(String field) {
        var request = request();
        switch (field) {
            case "city-null" -> request.setCity(null);
            case "city-blank" -> request.setCity(" ");
            case "postal-null" -> request.setPostalCode(null);
            case "postal-blank" -> request.setPostalCode(" ");
            case "country-null" -> request.setCountryCode(null);
            case "country-lower" -> request.setCountryCode("au");
            case "country-long" -> request.setCountryCode("AUS");
            default -> throw new AssertionError(field);
        }
        assertFalse(validator.validate(request).isEmpty());
    }

    @Test void o12UnicodeAddressIsPreservedByValidation() {
        var request = request(); request.setDeliveryAddress("悉尼大学 1号楼 🏠"); request.setCity("悉尼");
        assertTrue(validator.validate(request).isEmpty()); assertEquals("悉尼大学 1号楼 🏠", request.getDeliveryAddress());
    }
}
