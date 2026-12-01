package edu.team.harbor.integration.full;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.bank.model.Account;
import edu.team.harbor.bank.repository.AccountRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.net.http.*;
import java.time.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Actual six-process challenges. Default retry budgets are intentionally not raised to twenty. */
@Tag("challenge") @Tag("full-system")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LiveChallengeSystemTest extends AbstractFullSystemFixture {
    final List<ResponseBoundaryProxy> proxies = new ArrayList<>();
    final Map<String, List<String>> overrides = new HashMap<>();
    @Override boolean submittedDefaults() { return true; }
    @Override List<String> extraArguments(String name) { return overrides.getOrDefault(name, List.of()); }

    @AfterEach void restoreChallengeEnvironment(TestInfo info) throws Exception {
        Throwable failure = null;
        try { diagnosticSnapshot(info); } catch (Throwable exception) { failure = exception; }
        try {
            bankLink.hold = false; bankLink.armed.set(false);
            for (var proxy : proxies) proxy.clear();
            new TransactionTemplate(bean("store", PlatformTransactionManager.class)).executeWithoutResult(tx -> {
                for (var warehouse : bean("store", WarehouseRegistryRepository.class).findAll())
                    warehouse.setBaseUrl("http://127.0.0.1:" + ports.get(warehouse.getWarehouseId().equals(A) ? "warehouse_a" : "warehouse_b"));
            });
            boolean changedStore = pauseStoreWorkflow || overrides.containsKey("store");
            overrides.clear(); pauseStoreWorkflow = false;
            for (String name : List.of("bank", "warehouse_a", "warehouse_b", "delivery", "email"))
                if (!processes.containsKey(name) || !processes.get(name).isAlive()) start(name);
            if (changedStore || !processes.containsKey("store") || !processes.get("store").isAlive()) { stop("store"); start("store"); }
            policy(null, 400); customer = login("customer"); poorCustomer = login("customer2");
        } catch (Throwable exception) {
            if (failure == null) failure = exception; else failure.addSuppressed(exception);
        } finally {
            for (var proxy : proxies) try { proxy.close(); } catch (Throwable exception) {
                if (failure == null) failure = exception; else failure.addSuppressed(exception);
            }
            proxies.clear();
        }
        if (failure instanceof Error error) throw error;
        if (failure instanceof Exception exception) throw exception;
    }

    void diagnosticSnapshot(TestInfo info) throws Exception {
        var facts = new LinkedHashMap<String, Object>(); facts.put("test", info.getDisplayName()); facts.put("at", Instant.now());
        facts.put("submittedRetryDefaults", true); facts.put("observationOnly", true);
        facts.put("orders", bean("store", StoreOrderRepository.class).findAll().stream().map(order -> Map.of("orderId", order.getId(), "status", order.getStatus(), "quantity", order.getQuantity(), "cancelRequested", order.isCancelRequested())).toList());
        facts.put("operations", bean("store", ExternalOperationRepository.class).findAll().stream().map(operation -> Map.of(
                "operationId", operation.getOperationId(), "type", operation.getType(), "state", operation.getState(),
                "attempts", operation.getAttempts(), "error", Objects.toString(operation.getLastErrorCode(), ""))).toList());
        facts.put("processes", processes.entrySet().stream().map(entry -> Map.of("instance", entry.getKey(), "alive", entry.getValue().isAlive())).toList());
        facts.put("bankAccounts", bean("bank", AccountRepository.class).findAll().stream().map(account -> Map.of("accountId", account.getAccountId(), "balance", account.getBalance())).toList());
        var inventory = new LinkedHashMap<String, Object>();
        for (String name : List.of("warehouse_a", "warehouse_b")) inventory.put(name,
                bean(name, edu.team.harbor.warehouse.repository.StockItemRepository.class).findAll().stream().map(item -> Map.of(
                        "productId", item.getProductId(), "onHand", item.getOnHand(), "reserved", item.getReserved(), "available", item.available())).toList());
        facts.put("inventory", inventory);
        Files.writeString(evidence.resolve("challenge-observation-" + UUID.randomUUID() + ".json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(facts));
    }

    Map<String, Object> intent(UUID product, int quantity) {
        var body = new LinkedHashMap<String, Object>();
        body.put("productId", product); body.put("quantity", quantity); body.put("recipientEmail", "customer@example.test");
        body.put("deliveryAddress", "1 University Avenue"); body.put("city", "Sydney"); body.put("postalCode", "2006"); body.put("countryCode", "AU"); return body;
    }
    HttpResponse<String> post(Customer who, String path, String body, String key, boolean csrf) throws Exception {
        var builder = HttpRequest.newBuilder(storeUri(path)).timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json");
        if (csrf) builder.header(who.csrfHeader(), who.csrfToken());
        if (key != null) builder.header("Idempotency-Key", key);
        return who.client().send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    UUID accepted(HttpResponse<String> response) throws Exception {
        assertEquals(202, response.statusCode(), response.body()); return UUID.fromString(mapper.readTree(response.body()).path("id").asText());
    }
    BigDecimal bankTotal() { return bean("bank", AccountRepository.class).findAll().stream().map(Account::getBalance).reduce(BigDecimal.ZERO, BigDecimal::add); }
    long refunds(UUID order) { return transactions(order).stream().filter(t -> t.getType() == edu.team.harbor.bank.model.TransactionRecord.Type.REFUND && t.getStatus() == OperationStatus.SUCCEEDED).count(); }
    void conserved(BigDecimal before) {
        assertEquals(0, before.compareTo(bankTotal()), "No money may appear or disappear.");
        assertTrue(bean("bank", AccountRepository.class).findAll().stream().allMatch(a -> a.getBalance().signum() >= 0));
    }
    void inventorySafe(UUID product) {
        for (String warehouse : List.of("warehouse_a", "warehouse_b")) {
            var value = bean(warehouse, edu.team.harbor.warehouse.repository.StockItemRepository.class)
                    .findByWarehouseIdAndProductId(warehouse.endsWith("a") ? A : B, product);
            value.ifPresent(item -> { assertTrue(item.getReserved() >= 0); assertTrue(item.getOnHand() >= item.getReserved()); assertEquals(item.getOnHand() - item.getReserved(), item.available()); });
        }
    }
    void observe(UUID product, BooleanSupplier done, int seconds, Runnable forbiddenStateCheck) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        do {
            inventorySafe(product); forbiddenStateCheck.run(); if (done.getAsBoolean()) return;
            TimeUnit.MILLISECONDS.sleep(100);
        } while (System.nanoTime() < deadline);
        fail("Challenge did not converge. Product=" + product + "; evidence=" + evidence);
    }
    void pauseWorkflow() throws Exception { stop("store"); pauseStoreWorkflow = true; start("store"); }
    void resumeWorkflow() throws Exception { stop("store"); pauseStoreWorkflow = false; start("store"); }
    ResponseBoundaryProxy proxy(String service) throws Exception { var proxy = new ResponseBoundaryProxy(ports.get(service)); proxies.add(proxy); return proxy; }
    void routeWarehouse(UUID id, ResponseBoundaryProxy proxy) {
        new TransactionTemplate(bean("store", PlatformTransactionManager.class)).executeWithoutResult(tx ->
                bean("store", WarehouseRegistryRepository.class).findByWarehouseId(id).orElseThrow().setBaseUrl(proxy.url()));
    }
    void routeStore(String property, ResponseBoundaryProxy proxy, String... other) throws Exception {
        stop("store"); var args = new ArrayList<>(List.of("--" + property + "=" + proxy.url())); args.addAll(List.of(other));
        overrides.put("store", args); start("store");
    }
    void forceStop(String name) throws Exception {
        Process process = processes.remove(name); assertNotNull(process); process.destroyForcibly();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Test-owned process must terminate.");
    }
    void committed(ResponseBoundaryProxy.Rule rule) throws Exception {
        assertTrue(rule.await(Duration.ofSeconds(40)), "The exact upstream boundary must be reached.");
        assertEquals(200, rule.upstreamStatus, rule.upstreamBody); assertTrue(rule.upstreamBody.contains("SUCCEEDED"), rule.upstreamBody);
    }

    @Order(1) @ParameterizedTest(name = "W01-W05 actual quantity={0}") @ValueSource(ints = {1, 4, 7, 8, 11, 12})
    void completeInventoryBoundariesThroughRealStore(int quantity) throws Exception {
        UUID product = product(4, 7); BigDecimal before = balance(), total = bankTotal(); UUID order = create(customer, product, quantity);
        if (quantity > 11) { cancelled(order); assertEquals(0, successfulPayments(order)); assertEquals(0, plans(order)); assertStock(product, 4, 7); }
        else {
            observe(product, () -> orderState(order) == OrderStatus.COMPLETED, 100, () -> assertTrue(successfulPayments(order) <= 1)); sent(order, 3);
            assertEquals(quantity, allocations(order).stream().mapToLong(OrderAllocation::getQuantity).sum());
            assertEquals(11 - quantity, stock("warehouse_a", product).getOnHand() + stock("warehouse_b", product).getOnHand());
            assertEquals(0, before.subtract(BigDecimal.valueOf(quantity)).compareTo(balance())); assertEquals(1, plans(order));
        }
        conserved(total); record("challenge-stock-" + quantity, order);
    }

    @Order(2) @ParameterizedTest @ValueSource(ints = {1, 3, 4})
    void w06AbsentProductIsNotAnUnreachableWarehouse(int quantity) throws Exception {
        UUID product = product(-1, 3); UUID order = create(customer, product, quantity);
        if (quantity <= 3) { completed(order); assertEquals(B, allocations(order).get(0).getWarehouseId()); assertEquals(3 - quantity, stock("warehouse_b", product).getOnHand()); }
        else { cancelled(order); assertEquals(0, successfulPayments(order)); assertEquals(0, plans(order)); }
        record("challenge-absence-" + quantity, order);
    }

    @Order(3) @Test void id02ConcurrentIdenticalRequestsAcceptOneIntent() throws Exception {
        UUID product = product(4, 7); String key = UUID.randomUUID().toString(), body = mapper.writeValueAsString(intent(product, 2));
        var pool = Executors.newFixedThreadPool(8); var start = new CountDownLatch(1); var responses = new ArrayList<Future<HttpResponse<String>>>();
        try {
            for (int i = 0; i < 20; i++) responses.add(pool.submit(() -> { start.await(); return post(customer, "/api/v1/orders", body, key, true); }));
            start.countDown(); Set<UUID> ids = new HashSet<>(); for (var response : responses) ids.add(accepted(response.get(30, TimeUnit.SECONDS)));
            assertEquals(1, ids.size()); UUID order = ids.iterator().next(); completed(order);
            assertEquals(1, successfulPayments(order)); assertEquals(1, plans(order)); assertEquals(3, notices(order).size()); assertStock(product, 2, 7); record("challenge-concurrent-replay", order);
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Order(4) @ParameterizedTest @ValueSource(strings = {"quantity", "recipientEmail", "deliveryAddress", "city", "postalCode", "countryCode"})
    void id03EveryShippingIntentFieldParticipatesInConflictDetection(String field) throws Exception {
        UUID product = product(4, 7); String key = UUID.randomUUID().toString(); var body = intent(product, 1);
        UUID order = accepted(post(customer, "/api/v1/orders", mapper.writeValueAsString(body), key, true));
        body.put(field, switch (field) { case "quantity" -> 2; case "recipientEmail" -> "another@example.test"; case "countryCode" -> "NZ"; default -> "changed"; });
        assertEquals(409, post(customer, "/api/v1/orders", mapper.writeValueAsString(body), key, true).statusCode());
        completed(order); assertEquals(1, successfulPayments(order)); assertEquals(1, plans(order)); record("challenge-conflict-" + field, order);
    }

    @Order(5) @ParameterizedTest @NullSource @ValueSource(strings = {"", " ", "bad/key", "bad:key", "key?value"})
    void id06InvalidIdempotencyKeysLeaveNoOrder(String key) throws Exception {
        UUID product = product(4, 7); long before = bean("store", StoreOrderRepository.class).count();
        assertEquals(400, post(customer, "/api/v1/orders", mapper.writeValueAsString(intent(product, 1)), key, true).statusCode());
        assertEquals(before, bean("store", StoreOrderRepository.class).count()); assertStock(product, 4, 7);
    }

    @Order(6) @ParameterizedTest @ValueSource(strings = {"0", "-1", "null", "1.5", "2147483648", "true", "\"2\"", "\" 2 \"", "\"+2\"", "\"\"",
            "2.0", "2e0", "-2147483649", "false", "{}", "[]", "[2]", "missing"})
    void o02JsonCannotCoerceAnInvalidQuantityIntoAnAcceptedOrder(String quantity) throws Exception {
        UUID product = product(4, 7); String valid = mapper.writeValueAsString(intent(product, 1));
        assertTrue(valid.contains("\"quantity\":1")); String body;
        if (quantity.equals("missing")) { var fields = new LinkedHashMap<>(intent(product, 1)); fields.remove("quantity"); body = mapper.writeValueAsString(fields); }
        else body = valid.replace("\"quantity\":1", "\"quantity\":" + quantity);
        var before = quantityEffects();
        assertEquals(400, post(customer, "/api/v1/orders", body, UUID.randomUUID().toString(), true).statusCode(), "Strict quantity intent must not be silently coerced.");
        assertEquals(before, quantityEffects()); assertStock(product, 4, 7);
    }

    Map<String, Long> quantityEffects() {
        return Map.of("orders", bean("store", StoreOrderRepository.class).count(), "sagas", bean("store", OrderSagaRepository.class).count(),
                "operations", bean("store", ExternalOperationRepository.class).count(), "allocations", bean("store", OrderAllocationRepository.class).count(),
                "notifications", bean("store", edu.team.harbor.store.notification.repository.NotificationRecordRepository.class).count(),
                "bankTransactions", bean("bank", edu.team.harbor.bank.repository.TransactionRecordRepository.class).count(),
                "deliveryPlans", bean("delivery", edu.team.harbor.delivery.repository.DeliveryPlanRepository.class).count(),
                "warehouseAReservations", bean("warehouse_a", edu.team.harbor.warehouse.repository.StockReservationRepository.class).count(),
                "warehouseBReservations", bean("warehouse_b", edu.team.harbor.warehouse.repository.StockReservationRepository.class).count());
    }

    @Order(6) @Test void o02JsonIntegerQuantityStillCompletesNormally() throws Exception {
        UUID product = product(4, 7); String body = mapper.writeValueAsString(intent(product, 2)), key = UUID.randomUUID().toString();
        UUID order = accepted(post(customer, "/api/v1/orders", body, key, true));
        assertEquals(order, accepted(post(customer, "/api/v1/orders", body, key, true)));
        completed(order); sent(order, 3); assertEquals(1, successfulPayments(order)); assertEquals(1, plans(order));
        assertEquals(3, notices(order).size()); assertStock(product, 2, 7); record("challenge-quantity-positive", order);
    }

    @Order(7) @Test void a05AndA07OwnershipAndCsrfProtectCancellation() throws Exception {
        pauseWorkflow(); UUID product = product(4, 7); UUID order = create(customer, product, 2);
        assertEquals(403, post(customer, "/api/v1/orders/" + order + "/cancellation", "{}", null, false).statusCode());
        assertEquals(404, post(poorCustomer, "/api/v1/orders/" + order + "/cancellation", "{}", null, true).statusCode());
        assertFalse(bean("store", StoreOrderRepository.class).findById(order).orElseThrow().isCancelRequested());
        assertEquals(202, post(customer, "/api/v1/orders/" + order + "/cancellation", "{}", null, true).statusCode());
        resumeWorkflow(); cancelled(order); assertEquals(0, successfulPayments(order)); assertEquals(0, plans(order)); record("challenge-cancel-security", order);
    }

    @Order(8) @Test void id07PriceChangeDoesNotRepriceAPersistedIntent() throws Exception {
        pauseWorkflow(); UUID product = product(4, 7); String key = UUID.randomUUID().toString(), body = mapper.writeValueAsString(intent(product, 2));
        UUID order = accepted(post(customer, "/api/v1/orders", body, key, true));
        new TransactionTemplate(bean("store", PlatformTransactionManager.class)).executeWithoutResult(tx -> {
            var value = bean("store", ProductRepository.class).findById(product).orElseThrow(); value.setUnitPrice(new BigDecimal("99.00")); value.setActive(false);
        });
        var replay = post(customer, "/api/v1/orders", body, key, true); assertEquals(order, accepted(replay));
        assertEquals(0, new BigDecimal("2.00").compareTo(mapper.readTree(replay.body()).path("totalAmount").decimalValue()));
        resumeWorkflow(); completed(order); assertEquals(0, new BigDecimal("2.00").compareTo(transactions(order).get(0).getAmount())); record("challenge-price-snapshot", order);
    }

    @Order(9) @Test void w08HealthyWarehouseContinuesWhenOtherWarehouseIsOffline() throws Exception {
        UUID product = product(4, 7); stop("warehouse_a"); UUID order = create(customer, product, 6);
        completed(order); assertEquals(1, allocations(order).size()); assertEquals(B, allocations(order).get(0).getWarehouseId());
        assertEquals(1, successfulPayments(order)); record("challenge-healthy-warehouse", order);
    }

    @Order(10) @Test void w09UnknownWarehouseCannotBeDeclaredEmpty() throws Exception {
        UUID product = product(4, 7); stop("warehouse_a"); UUID order = create(customer, product, 8);
        await(() -> !bean("store", StockObservationRepository.class).findByOrderIdOrderByWarehouseIdAsc(order).isEmpty(), 30, "A failed scan must actually occur.");
        assertEquals(0, successfulPayments(order)); assertEquals(0, plans(order)); assertNotEquals(OrderStatus.CANCELLED, orderState(order));
        start("warehouse_a"); completed(order); assertEquals(1, successfulPayments(order)); record("challenge-stock-unknown-recovery", order);
    }

    @Order(11) @Test void w10TwoCustomersCannotBothConsumeMoreThanCombinedStock() throws Exception {
        new TransactionTemplate(bean("bank", PlatformTransactionManager.class)).executeWithoutResult(tx -> bean("bank", AccountRepository.class).findById("customer2-account").orElseThrow().setBalance(new BigDecimal("100.00")));
        UUID product = product(4, 7); BigDecimal total = bankTotal(); var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        try {
            var one = pool.submit(() -> { start.await(); return create(customer, product, 6); });
            var two = pool.submit(() -> { start.await(); return create(poorCustomer, product, 6); }); start.countDown();
            UUID a = one.get(30, TimeUnit.SECONDS), b = two.get(30, TimeUnit.SECONDS);
            observe(product, () -> Set.of(OrderStatus.CANCELLED, OrderStatus.COMPLETED).contains(orderState(a)) && Set.of(OrderStatus.CANCELLED, OrderStatus.COMPLETED).contains(orderState(b)), 150,
                    () -> assertFalse(orderState(a) == OrderStatus.COMPLETED && orderState(b) == OrderStatus.COMPLETED));
            for (UUID order : List.of(a, b)) if (orderState(order) == OrderStatus.CANCELLED) cancelled(order); else completed(order);
            long winners = List.of(a, b).stream().filter(id -> orderState(id) == OrderStatus.COMPLETED).count(); assertTrue(winners <= 1);
            assertEquals(11 - 6 * winners, stock("warehouse_a", product).getOnHand() + stock("warehouse_b", product).getOnHand());
            assertEquals(0, stock("warehouse_a", product).getReserved() + stock("warehouse_b", product).getReserved()); conserved(total);
            record("challenge-stock-race-a", a); record("challenge-stock-race-b", b);
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Order(12) @Test void d04CommittedWarehouseResponseLossDoesNotReleasePickupEarly() throws Exception {
        var proxy = proxy("warehouse_b"); routeWarehouse(B, proxy);
        var fault = proxy.arm(request -> request.method().equals("PUT") && request.path().endsWith("/commit"), ResponseBoundaryProxy.Boundary.DROP_AFTER_COMMIT);
        UUID product = product(4, 7); UUID order = create(customer, product, 9);
        committed(fault); assertEquals(1, successfulPayments(order));
        assertEquals(ReservationState.COMMITTED, bean("warehouse_b", edu.team.harbor.warehouse.repository.StockReservationRepository.class).findByReserveOperationId(
                allocations(order).stream().filter(part -> part.getWarehouseId().equals(B)).findFirst().orElseThrow().getReserveOperationId()).orElseThrow().getState());
        var plan = bean("delivery", edu.team.harbor.delivery.repository.DeliveryPlanRepository.class).findAll().stream().filter(p -> p.getOrderId().equals(order)).findFirst().orElseThrow();
        assertFalse(plan.isInventoryReady()); assertFalse(plan.isPickedUp());
        proxy.clear(); completed(order); assertStock(product, 0, 2); assertEquals(1, plans(order)); record("challenge-commit-response-loss", order);
    }

    @Order(13) @Test void r01BankCommittedBeforeStoreCrashIsReconciledWithoutAnotherPayment() throws Exception {
        var proxy = proxy("bank"); routeStore("harbor.integration.bank-base-url", proxy);
        var fault = proxy.arm(request -> request.method().equals("PUT") && request.path().startsWith("/internal/v1/transfers/"), ResponseBoundaryProxy.Boundary.AFTER_COMMIT);
        proxy.blockedQueries = request -> request.method().equals("GET") && request.path().startsWith("/internal/v1/transfers/");
        UUID product = product(4, 7); BigDecimal before = balance(); UUID order = create(customer, product, 2); committed(fault);
        forceStop("store"); assertEquals(1, successfulPayments(order)); assertEquals(0, plans(order));
        proxy.clear(); start("store"); completed(order); assertEquals(1, successfulPayments(order));
        assertEquals(0, before.subtract(new BigDecimal("2.00")).compareTo(balance())); record("challenge-payment-crash", order);
    }

    @Order(14) @Test void r02DeliveryAcceptanceSurvivesStoreCrashBeforeLocalReceipt() throws Exception {
        var proxy = proxy("delivery"); routeStore("harbor.integration.delivery-base-url", proxy);
        var fault = proxy.arm(request -> request.method().equals("PUT") && request.path().matches("/internal/v1/deliveries/[0-9a-f-]+"), ResponseBoundaryProxy.Boundary.AFTER_COMMIT);
        UUID product = product(4, 7); UUID order = create(customer, product, 2); committed(fault); forceStop("store");
        assertEquals(1, plans(order)); assertEquals(1, successfulPayments(order));
        proxy.clear(); start("store"); completed(order); assertEquals(1, plans(order)); assertEquals(1, successfulPayments(order)); record("challenge-acceptance-crash", order);
    }

    @Order(15) @Test void c05CancellationDuringCommittedUnknownPaymentRefundsOnlyOnce() throws Exception {
        bankLink.armed.set(true); UUID product = product(4, 7); BigDecimal before = balance(); UUID order = create(customer, product, 2);
        try {
            await(() -> bankLink.hold && unknownPayment(order), 40, "Actual debit hidden from Store");
            assertEquals(202, mutate(customer, "/api/v1/orders/" + order + "/cancellation", "{}").statusCode()); assertEquals(0, plans(order));
        } finally { bankLink.hold = false; bankLink.armed.set(false); }
        cancelled(order); assertEquals(1, successfulPayments(order)); assertEquals(1, refunds(order)); assertStock(product, 4, 7);
        assertEquals(0, before.compareTo(balance())); record("challenge-cancel-unknown", order);
    }

    @Order(16) @ParameterizedTest @ValueSource(ints = {1, 10})
    void t05RapidStagesStillProduceThreeDistinctNotifications(int delay) throws Exception {
        policy(null, delay); UUID product = product(4, 7); UUID order = create(customer, product, 2); completed(order);
        assertEquals(3, notices(order).size());
        assertEquals(Set.of(NotificationType.PICKED_UP, NotificationType.IN_TRANSIT, NotificationType.DELIVERED), new HashSet<>(notices(order).stream().map(n -> n.getType()).toList()));
        assertEquals(1, successfulPayments(order)); assertEquals(1, plans(order)); record("challenge-fast-stages-" + delay, order);
    }

    @Order(17) @ParameterizedTest @ValueSource(strings = {"REQUEST_RECEIVED", "PICKED_UP", "IN_TRANSIT"})
    void t16LossFromEachBoundaryCompensatesOnlyItsOwnOrder(String stage) throws Exception {
        policy(stage, 100); UUID product = product(4, 7); BigDecimal before = balance(); UUID order = create(customer, product, 9); cancelled(order);
        assertEquals(1, successfulPayments(order)); assertEquals(1, refunds(order)); assertStock(product, 4, 7); assertEquals(0, before.compareTo(balance()));
        assertTrue(notices(order).stream().noneMatch(n -> n.getType() == NotificationType.DELIVERED)); record("challenge-loss-" + stage, order);
    }

    @Order(18) @Test void e01MailOutageDoesNotUndoSuccessfulBusiness() throws Exception {
        stop("email"); UUID product = product(4, 7); UUID order = create(customer, product, 2);
        observe(product, () -> orderState(order) == OrderStatus.COMPLETED, 100, () -> assertEquals(0, refunds(order)));
        assertEquals(3, notices(order).size()); assertTrue(notices(order).stream().allMatch(n -> n.getStatus() == NotificationStatus.PENDING));
        await(() -> broker.getQueueInfo("harbor.email.send.v1").getMessageCount() >= 3, 30, "Durable broker backlog");
        start("email"); sent(order, 3); assertEquals(0, refunds(order)); record("challenge-email-offline", order);
    }

    @Order(19) @Test void r06SubmittedDefaultBudgetsSurviveStoreRestartDuringPaymentOutage() throws Exception {
        bankLink.armed.set(true); UUID product = product(4, 7); UUID order = create(customer, product, 2);
        try {
            await(() -> bankLink.hold && unknownPayment(order), 40, "Actual debit before default-budget recovery");
            await(() -> bean("store", RecoveryRecordRepository.class).findByKindAndResourceId("OPERATION",
                    bean("store", ExternalOperationRepository.class).findByOrderIdAndBusinessKey(order, "normal:payment").orElseThrow().getOperationId()).isPresent(), 150, "Default attempt budget must reach a persisted recovery round");
            UUID operation = bean("store", ExternalOperationRepository.class).findByOrderIdAndBusinessKey(order, "normal:payment").orElseThrow().getOperationId();
            int rounds = bean("store", RecoveryRecordRepository.class).findByKindAndResourceId("OPERATION", operation).orElseThrow().getRounds();
            forceStop("store"); start("store");
            assertTrue(bean("store", RecoveryRecordRepository.class).findByKindAndResourceId("OPERATION", operation).orElseThrow().getRounds() >= rounds);
            assertEquals(1, successfulPayments(order)); assertEquals(0, plans(order));
        } finally { bankLink.hold = false; bankLink.armed.set(false); }
        // At least one automatic recovery round remains; no test edits attempts or nextAttemptAt.
        completed(order); assertEquals(1, successfulPayments(order)); record("challenge-default-budget", order);
    }

    @Order(20) @Test void d05ReadyEventsCanOvertakeTheirHttpResponseWithoutMissingNotifications() throws Exception {
        policy(null, 1); var proxy = proxy("delivery"); routeStore("harbor.integration.delivery-base-url", proxy);
        var fault = proxy.arm(request -> request.method().equals("PUT") && request.path().endsWith("/inventory-ready"), ResponseBoundaryProxy.Boundary.AFTER_COMMIT);
        UUID product = product(4, 7); UUID order = create(customer, product, 9); committed(fault);
        await(() -> bean("delivery", edu.team.harbor.delivery.repository.DeliveryPlanRepository.class).findAll().stream()
                .anyMatch(plan -> plan.getOrderId().equals(order) && plan.getStage() == DeliveryStage.DELIVERED), 30, "Actual delivery advances while the ready response is held");
        proxy.clear(); completed(order); assertEquals(3, notices(order).size()); assertEquals(1, successfulPayments(order)); assertStock(product, 0, 2);
        record("challenge-ready-response-overtaken", order);
    }

    @Order(21) @Test void c08CancellationCannotUndoAnAlreadyAcceptedButHiddenDelivery() throws Exception {
        var proxy = proxy("delivery"); routeStore("harbor.integration.delivery-base-url", proxy);
        var fault = proxy.arm(request -> request.method().equals("PUT") && request.path().matches("/internal/v1/deliveries/[0-9a-f-]+"), ResponseBoundaryProxy.Boundary.AFTER_COMMIT);
        UUID product = product(4, 7); UUID order = create(customer, product, 2); committed(fault);
        var response = post(customer, "/api/v1/orders/" + order + "/cancellation", "{}", null, true);
        assertTrue(Set.of(202, 409).contains(response.statusCode()), response.body()); proxy.clear(); completed(order);
        if (response.statusCode() == 202) assertEquals(CancellationState.REJECTED, bean("store", CancellationRecordRepository.class).findByOrderId(order).orElseThrow().getState());
        assertEquals(0, refunds(order)); assertEquals(1, plans(order)); record("challenge-hidden-accepted-cancellation", order);
    }

    @Order(22) @Test void c15SlowPaymentKeepsQueriesAvailableAndOtherCancellationEventuallyCompletes() throws Exception {
        pauseWorkflow(); UUID slowProduct = product(4, 7), otherProduct = product(4, 7);
        UUID slowOrder = create(customer, slowProduct, 2);
        var proxy = proxy("bank");
        var fault = proxy.arm(request -> request.method().equals("PUT") && request.body().contains(slowOrder.toString()), ResponseBoundaryProxy.Boundary.BEFORE_REQUEST);
        overrides.put("store", List.of("--harbor.integration.bank-base-url=" + proxy.url(), "--harbor.integration.read-timeout=PT10S"));
        resumeWorkflow(); assertTrue(fault.await(Duration.ofSeconds(40)), "A real in-progress send must hold the gate.");
        UUID otherOrder = create(poorCustomer, otherProduct, 1);
        var pool = Executors.newSingleThreadExecutor(); long began = System.nanoTime();
        try {
            var cancellation = pool.submit(() -> post(poorCustomer, "/api/v1/orders/" + otherOrder + "/cancellation", "{}", null, true));
            var read = customer.client().send(HttpRequest.newBuilder(storeUri("/api/v1/orders/" + slowOrder)).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, read.statusCode());
            proxy.clear(); assertEquals(202, cancellation.get(20, TimeUnit.SECONDS).statusCode());
            Files.writeString(evidence.resolve("cross-order-gate-observation.json"), mapper.writeValueAsString(Map.of("slowOrder", slowOrder,
                    "otherOrder", otherOrder, "elapsedMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began), "readAvailable", true)));
        } finally { proxy.clear(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
        completed(slowOrder); cancelled(otherOrder); assertEquals(0, plans(otherOrder)); assertEquals(0, successfulPayments(otherOrder));
        record("challenge-cross-order-slow-payment", slowOrder); record("challenge-cross-order-cancel", otherOrder);
    }

    @Order(23) @Test void a01SeededAccountsUseHashesAndDifferentAuthenticatedIdentities() throws Exception {
        var users = bean("store", edu.team.harbor.store.auth.repository.UserAccountRepository.class);
        for (String name : List.of("customer", "customer2")) {
            var account = users.findByUsername(name).orElseThrow(); String hash = account.getPasswordHash();
            assertNotEquals("demo-only-test-password", hash);
            String bcrypt = hash.startsWith("{bcrypt}") ? hash.substring(8) : hash;
            assertTrue(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().matches("demo-only-test-password", bcrypt));
        }
        assertNotEquals(users.findByUsername("customer").orElseThrow().getId(), users.findByUsername("customer2").orElseThrow().getId());
        assertNotEquals(users.findByUsername("customer").orElseThrow().getBankAccountRef(), users.findByUsername("customer2").orElseThrow().getBankAccountRef());
    }

    @Order(24) @ParameterizedTest @ValueSource(strings = {"unknown-product", "missing-product", "invalid-email", "partial-city", "partial-country", "lower-country", "address-limit", "userId", "price", "status", "cart"})
    void o06ToO11MalformedIntentIsRejectedAtomically(String corruption) throws Exception {
        UUID product = product(4, 7); var body = intent(product, 1); int expected = 400;
        switch (corruption) {
            case "unknown-product" -> { body.put("productId", UUID.randomUUID()); expected = 404; }
            case "missing-product" -> body.remove("productId");
            case "invalid-email" -> body.put("recipientEmail", "not-an-email");
            case "partial-city" -> body.remove("city");
            case "partial-country" -> body.remove("countryCode");
            case "lower-country" -> body.put("countryCode", "au");
            case "address-limit" -> body.put("deliveryAddress", "a".repeat(256));
            case "userId" -> body.put("userId", UUID.randomUUID());
            case "price" -> body.put("price", "0.01");
            case "status" -> body.put("status", "COMPLETED");
            case "cart" -> body.put("products", List.of(product, UUID.randomUUID()));
            default -> throw new AssertionError(corruption);
        }
        long orders = bean("store", StoreOrderRepository.class).count(), sagas = bean("store", OrderSagaRepository.class).count();
        assertEquals(expected, post(customer, "/api/v1/orders", mapper.writeValueAsString(body), UUID.randomUUID().toString(), true).statusCode());
        assertEquals(orders, bean("store", StoreOrderRepository.class).count()); assertEquals(sagas, bean("store", OrderSagaRepository.class).count()); assertStock(product, 4, 7);
    }

    @Order(25) @ParameterizedTest @ValueSource(ints = {1, 100, 101})
    void id06KeyLengthLimitsMatchThePersistedIntent(int length) throws Exception {
        UUID product = product(4, 7); String key = "k".repeat(length); String body = mapper.writeValueAsString(intent(product, 1));
        long before = bean("store", StoreOrderRepository.class).count(); var response = post(customer, "/api/v1/orders", body, key, true);
        if (length > 100) { assertEquals(400, response.statusCode()); assertEquals(before, bean("store", StoreOrderRepository.class).count()); }
        else { UUID order = accepted(response); completed(order); assertEquals(order, accepted(post(customer, "/api/v1/orders", body, key, true))); }
    }

    @Order(26) @Test void c01AndC10ConcurrentEarlyCancellationsNeverSendAnyNormalOperation() throws Exception {
        pauseWorkflow(); UUID product = product(4, 7); UUID order = create(customer, product, 2);
        var pool = Executors.newFixedThreadPool(4); var start = new CountDownLatch(1); var responses = new ArrayList<Future<HttpResponse<String>>>();
        try {
            for (int i = 0; i < 8; i++) responses.add(pool.submit(() -> { start.await(); return post(customer, "/api/v1/orders/" + order + "/cancellation", "{}", null, true); }));
            start.countDown(); for (var response : responses) assertEquals(202, response.get(20, TimeUnit.SECONDS).statusCode());
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
        resumeWorkflow(); cancelled(order); assertEquals(0, successfulPayments(order)); assertEquals(0, refunds(order)); assertEquals(0, plans(order)); assertStock(product, 4, 7);
        record("challenge-concurrent-early-cancel", order);
    }

    @Order(27) @Test void id09NewRequestKeyIsANewOrderEvenForAnIdenticalBody() throws Exception {
        UUID product = product(4, 7); String body = mapper.writeValueAsString(intent(product, 2)); BigDecimal before = balance();
        UUID first = accepted(post(customer, "/api/v1/orders", body, UUID.randomUUID().toString(), true));
        UUID second = accepted(post(customer, "/api/v1/orders", body, UUID.randomUUID().toString(), true));
        assertNotEquals(first, second); completed(first); completed(second);
        assertEquals(1, successfulPayments(first)); assertEquals(1, successfulPayments(second)); assertEquals(0, before.subtract(new BigDecimal("4.00")).compareTo(balance()));
        assertEquals(7, stock("warehouse_a", product).getOnHand() + stock("warehouse_b", product).getOnHand());
    }

    @Order(28) @Test void m06BrokerOutOfOrderThenHistoryRaceStillCreatesOneNotificationPerStage() throws Exception {
        var proxy = proxy("delivery"); proxy.blockedQueries = request -> request.method().equals("GET") && request.path().endsWith("/events");
        routeStore("harbor.integration.delivery-base-url", proxy, "--harbor.messaging.enabled=false");
        UUID product = product(4, 7); UUID order = create(customer, product, 2);
        await(() -> bean("delivery", edu.team.harbor.delivery.repository.DeliveryPlanRepository.class).findAll().stream()
                .anyMatch(plan -> plan.getOrderId().equals(order) && plan.getStage() == DeliveryStage.DELIVERED), 80, "Actual delivery completes before staged event replay");
        var template = new org.springframework.amqp.rabbit.core.RabbitTemplate(connection);
        var originals = new TreeMap<Long, org.springframework.amqp.core.Message>(); var unrelated = new ArrayList<org.springframework.amqp.core.Message>();
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        try {
            while (originals.size() < 4 && System.nanoTime() < deadline) {
                var message = template.receive("harbor.store.delivery.v1", 200);
                if (message == null) continue;
                var payload = mapper.readTree(message.getBody()).path("payload");
                if (order.toString().equals(payload.path("orderId").asText())) originals.putIfAbsent(payload.path("sequence").asLong(), message);
                else unrelated.add(message);
            }
            assertEquals(Set.of(1L, 2L, 3L, 4L), originals.keySet(), "All four original upstream messages must be captured.");
            stop("store"); overrides.put("store", List.of("--harbor.integration.delivery-base-url=" + proxy.url())); start("store");
            template.send(MessageTypes.EVENTS_EXCHANGE, MessageTypes.DELIVERY_STAGE_CHANGED, originals.get(4L));
            await(() -> bean("store", edu.team.harbor.store.messaging.repository.DeliveryEventRecordRepository.class).findByOrderIdOrderBySequenceAsc(order).stream()
                    .anyMatch(event -> event.getSequence() == 4), 30, "Sequence four arrives first through the real consumer");
            assertNotEquals(OrderStatus.COMPLETED, orderState(order)); assertTrue(notices(order).isEmpty());
            proxy.clear();
            for (long sequence : new long[]{2, 1, 3}) template.send(MessageTypes.EVENTS_EXCHANGE, MessageTypes.DELIVERY_STAGE_CHANGED, originals.get(sequence));
            completed(order); assertEquals(3, notices(order).size()); assertEquals(1, successfulPayments(order)); assertEquals(1, plans(order));
            record("challenge-out-of-order-history-race", order);
        } finally {
            proxy.clear();
            for (var message : unrelated) template.send(MessageTypes.EVENTS_EXCHANGE, MessageTypes.DELIVERY_STAGE_CHANGED, message);
            // Restoring the originals is safe even after success; deduplication must absorb them.
            for (var message : originals.values()) template.send(MessageTypes.EVENTS_EXCHANGE, MessageTypes.DELIVERY_STAGE_CHANGED, message);
        }
    }
}
