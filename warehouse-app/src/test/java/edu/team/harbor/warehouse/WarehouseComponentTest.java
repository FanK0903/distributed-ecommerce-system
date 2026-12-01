package edu.team.harbor.warehouse;

import edu.team.harbor.warehouse.model.*;
import edu.team.harbor.warehouse.repository.*;
import edu.team.harbor.warehouse.service.InventoryService;
import edu.team.harbor.warehouse.errors.WarehouseException;
import edu.team.harbor.contracts.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "spring.datasource.url=jdbc:h2:mem:warehouse-component;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
    "harbor.warehouse-id=00000000-0000-4000-8000-00000000000a", "harbor.internal-service-token=component-test-only"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WarehouseComponentTest {
    static final UUID WAREHOUSE = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    @Autowired InventoryService inventory;
    @Autowired StockItemRepository stocks;
    @Autowired StockReservationRepository reservations;
    @Autowired StockMovementRepository movements;
    UUID product;
    @BeforeEach void reset() {
        movements.deleteAllInBatch(); reservations.deleteAllInBatch(); stocks.deleteAllInBatch();
        product = UUID.randomUUID(); stocks.save(new StockItem(WAREHOUSE, product, "TEST-MUG", 5));
    }
    ReservationCommand reserve(int quantity) { return new ReservationCommand(UUID.randomUUID(), UUID.randomUUID(), product, quantity, 1); }
    InventoryOperationCommand mutation(ReservationCommand c, String ref) { return new InventoryOperationCommand(UUID.randomUUID(), c.getOrderId(), c.getOperationId(), ref, "TEST", true); }
    @Test void reserveCommitRestoreAreIdempotent() {
        var c = reserve(2); var held = inventory.reserve(c.getOperationId(), c);
        assertEquals(held.getReservationRef(), inventory.reserve(c.getOperationId(), c).getReservationRef());
        var commit = mutation(c, held.getReservationRef()); inventory.commit(c.getOperationId(), commit); inventory.commit(c.getOperationId(), commit);
        assertEquals(3, inventory.stock(product).getOnHand()); assertEquals(0, inventory.stock(product).getReserved());
        var restore = mutation(c, held.getReservationRef()); inventory.restore(c.getOperationId(), restore); inventory.restore(c.getOperationId(), restore);
        assertEquals(5, inventory.stock(product).getOnHand()); assertEquals(3, movements.count());
    }
    @Test void releasePreventsLateCommit() {
        var c = reserve(2); var held = inventory.reserve(c.getOperationId(), c);
        inventory.release(c.getOperationId(), mutation(c, held.getReservationRef()));
        assertEquals(OperationStatus.DECLINED, inventory.commit(c.getOperationId(), mutation(c, held.getReservationRef())).getStatus());
        assertEquals(5, inventory.stock(product).getOnHand()); assertEquals(0, inventory.stock(product).getReserved());
    }
    @Test void declinedReservationDoesNotBecomeSuccessfulOnReplay() {
        var c = reserve(6); assertEquals(OperationStatus.DECLINED, inventory.reserve(c.getOperationId(), c).getStatus());
        assertEquals(OperationStatus.DECLINED, inventory.reserve(c.getOperationId(), c).getStatus()); assertEquals(0, movements.count());
    }
    @Test void changedReservationContentConflicts() {
        var c = reserve(2); inventory.reserve(c.getOperationId(), c); c.setQuantity(3);
        assertThrows(WarehouseException.class, () -> inventory.reserve(c.getOperationId(), c)); assertEquals(2, inventory.stock(product).getReserved());
    }
    @Test void missingProductIsDistinctFromZeroStock() {
        assertThrows(WarehouseException.class, () -> inventory.stock(UUID.randomUUID()));
        var c = reserve(5); inventory.reserve(c.getOperationId(), c); assertEquals(0, inventory.stock(product).getAvailable());
    }
    @Test void concurrentCommitAndReleaseHaveOneWinner() throws Exception {
        var c = reserve(2); var held = inventory.reserve(c.getOperationId(), c); var pool = Executors.newFixedThreadPool(2);
        var commit = mutation(c, held.getReservationRef()); var release = mutation(c, held.getReservationRef());
        try {
            var results = pool.invokeAll(List.<Callable<OperationStatus>>of(() -> inventory.commit(c.getOperationId(), commit).getStatus(), () -> inventory.release(c.getOperationId(), release).getStatus()));
            assertEquals(1, results.stream().filter(f -> { try { return f.get() == OperationStatus.SUCCEEDED; } catch (Exception e) { throw new AssertionError(e); } }).count());
        } finally { pool.shutdownNow(); }
        var state = inventory.reservation(c.getOperationId()).getState();
        assertTrue(Set.of(ReservationState.COMMITTED, ReservationState.RELEASED).contains(state));
        assertEquals(state == ReservationState.COMMITTED ? 3 : 5, inventory.stock(product).getOnHand()); assertEquals(0, inventory.stock(product).getReserved());
    }
    @Test void concurrentDuplicateReservationDoesNotReserveTwice() throws Exception {
        var c = reserve(2); var pool = Executors.newFixedThreadPool(2);
        try {
            var results = pool.invokeAll(List.<Callable<String>>of(() -> inventory.reserve(c.getOperationId(), c).getReservationRef(), () -> inventory.reserve(c.getOperationId(), c).getReservationRef()));
            assertEquals(results.get(0).get(), results.get(1).get());
        } finally { pool.shutdownNow(); }
        assertEquals(2, inventory.stock(product).getReserved()); assertEquals(1, reservations.count()); assertEquals(1, movements.count());
    }
    @Test void concurrentLastStockDoesNotOversell() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = reserve(4); var b = reserve(4);
            var results = pool.invokeAll(List.<Callable<OperationStatus>>of(() -> inventory.reserve(a.getOperationId(), a).getStatus(), () -> inventory.reserve(b.getOperationId(), b).getStatus()));
            assertEquals(1, results.stream().filter(f -> { try { return f.get() == OperationStatus.SUCCEEDED; } catch (Exception e) { throw new AssertionError(e); } }).count());
        } finally { pool.shutdownNow(); }
        assertEquals(4, inventory.stock(product).getReserved()); assertEquals(1, inventory.stock(product).getAvailable());
    }
}
