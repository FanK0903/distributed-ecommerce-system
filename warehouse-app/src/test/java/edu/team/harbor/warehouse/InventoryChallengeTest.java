package edu.team.harbor.warehouse;

import edu.team.harbor.contracts.*;
import edu.team.harbor.warehouse.model.*;
import edu.team.harbor.warehouse.repository.*;
import edu.team.harbor.warehouse.service.InventoryService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("challenge")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:warehouse-challenge;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.warehouse-id=00000000-0000-4000-8000-00000000000a",
        "harbor.internal-service-token=challenge-test-only"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class InventoryChallengeTest {
    static final UUID A = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    @Autowired InventoryService service;
    @Autowired StockItemRepository stocks;
    @Autowired StockReservationRepository reservations;
    @Autowired StockMovementRepository movements;
    UUID product;
    @BeforeEach void reset() {
        movements.deleteAllInBatch(); reservations.deleteAllInBatch(); stocks.deleteAllInBatch();
        product = UUID.randomUUID(); stocks.saveAndFlush(new StockItem(A, product, "CHALLENGE", 11));
    }
    ReservationCommand command(int quantity) { return new ReservationCommand(UUID.randomUUID(), UUID.randomUUID(), product, quantity, 1); }
    InventoryOperationCommand mutation(ReservationCommand request, String reference) {
        return new InventoryOperationCommand(UUID.randomUUID(), request.getOrderId(), request.getOperationId(), reference, "CHALLENGE", false);
    }
    void stock(int hand, int reserved) {
        var result = service.stock(product); assertEquals(hand, result.getOnHand()); assertEquals(reserved, result.getReserved());
        assertEquals(hand - reserved, result.getAvailable()); assertTrue(result.getOnHand() >= result.getReserved()); assertTrue(result.getReserved() >= 0);
    }

    @ParameterizedTest @ValueSource(ints = {1, 4, 7, 11, 12})
    void w04AndW05ExactAndInsufficientQuantities(int quantity) {
        var request = command(quantity); var result = service.reserve(request.getOperationId(), request);
        assertEquals(quantity <= 11 ? OperationStatus.SUCCEEDED : OperationStatus.DECLINED, result.getStatus());
        stock(11, quantity <= 11 ? quantity : 0);
        assertEquals(result.getStatus(), service.reserve(request.getOperationId(), request).getStatus());
    }

    @Test void w07AvailableExcludesOtherOrdersReservations() {
        var first = command(7); service.reserve(first.getOperationId(), first); var second = command(5);
        assertEquals(OperationStatus.DECLINED, service.reserve(second.getOperationId(), second).getStatus()); stock(11, 7);
    }

    @Test void w14NewRestoreIdsCannotIncreaseStockMoreThanOnce() {
        var request = command(7); var held = service.reserve(request.getOperationId(), request);
        service.commit(request.getOperationId(), mutation(request, held.getReservationRef())); stock(4, 0);
        var restore = mutation(request, held.getReservationRef()); service.restore(request.getOperationId(), restore); stock(11, 0);
        assertEquals(OperationStatus.DECLINED, service.restore(request.getOperationId(), mutation(request, held.getReservationRef())).getStatus());
        service.restore(request.getOperationId(), restore); stock(11, 0);
    }

    @Test void w16MaximumStockCanReserveCommitAndRestoreWithoutOverflow() {
        stocks.deleteAllInBatch(); stocks.saveAndFlush(new StockItem(A, product, "MAX", Integer.MAX_VALUE));
        var request = command(Integer.MAX_VALUE); var held = service.reserve(request.getOperationId(), request); stock(Integer.MAX_VALUE, Integer.MAX_VALUE);
        service.commit(request.getOperationId(), mutation(request, held.getReservationRef())); stock(0, 0);
        service.restore(request.getOperationId(), mutation(request, held.getReservationRef())); stock(Integer.MAX_VALUE, 0);
    }

    @Test void id11ReusingCommitIdForReleaseCannotApplyAnotherEffect() {
        var request = command(3); var held = service.reserve(request.getOperationId(), request);
        var commit = mutation(request, held.getReservationRef()); service.commit(request.getOperationId(), commit);
        assertThrows(RuntimeException.class, () -> service.release(request.getOperationId(), commit)); stock(8, 0);
    }

    @Test void c16ReleaseFencesLateCommitAndFreshReservationIsIndependent() {
        var request = command(3); var held = service.reserve(request.getOperationId(), request);
        service.release(request.getOperationId(), mutation(request, held.getReservationRef()));
        assertEquals(OperationStatus.DECLINED, service.commit(request.getOperationId(), mutation(request, held.getReservationRef())).getStatus());
        var next = command(11); assertEquals(OperationStatus.SUCCEEDED, service.reserve(next.getOperationId(), next).getStatus()); stock(11, 11);
    }

    @Test @Timeout(30) void w10ManyCustomersCompeteForOneFiniteStockPool() throws Exception {
        var pool = Executors.newFixedThreadPool(8); var start = new CountDownLatch(1); var results = new ArrayList<Future<OperationStatus>>();
        try {
            for (int i = 0; i < 12; i++) { var request = command(2); results.add(pool.submit(() -> { start.await(); return service.reserve(request.getOperationId(), request).getStatus(); })); }
            start.countDown(); int success = 0;
            for (var result : results) if (result.get(20, TimeUnit.SECONDS) == OperationStatus.SUCCEEDED) success++;
            assertEquals(5, success); stock(11, 10); assertEquals(12, reservations.count());
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test @Timeout(30) void w13CommitAndReleaseRemainStableUnderReplaysAfterRace() throws Exception {
        var request = command(4); var held = service.reserve(request.getOperationId(), request);
        var commit = mutation(request, held.getReservationRef()); var release = mutation(request, held.getReservationRef());
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        try {
            var one = pool.submit(() -> { start.await(); return service.commit(request.getOperationId(), commit); });
            var two = pool.submit(() -> { start.await(); return service.release(request.getOperationId(), release); }); start.countDown();
            var a = one.get(20, TimeUnit.SECONDS); var b = two.get(20, TimeUnit.SECONDS);
            assertEquals(1, List.of(a, b).stream().filter(result -> result.getStatus() == OperationStatus.SUCCEEDED).count());
            assertEquals(a.getStatus(), service.commit(request.getOperationId(), commit).getStatus());
            assertEquals(b.getStatus(), service.release(request.getOperationId(), release).getStatus());
            stock(a.getStatus() == OperationStatus.SUCCEEDED ? 7 : 11, 0);
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }
}
