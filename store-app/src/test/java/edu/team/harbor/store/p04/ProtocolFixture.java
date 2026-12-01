package edu.team.harbor.store.p04;

import com.sun.net.httpserver.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.team.harbor.contracts.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

// Test-only provider contract fixture. Never included in the application JAR.
final class ProtocolFixture implements AutoCloseable {
    static final UUID A = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    static final UUID B = UUID.fromString("00000000-0000-4000-8000-00000000000b");
    final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    final HttpServer server;
    final ExecutorService threads = Executors.newCachedThreadPool();
    final Map<UUID, ReservationCommand> reserves = new HashMap<>();
    final Map<UUID, UUID> reserveWarehouse = new HashMap<>();
    final Map<UUID, ReservationState> reservationStates = new HashMap<>();
    final Map<UUID, TransferResult> transfers = new HashMap<>();
    final Map<UUID, DeliveryRequest> requests = new HashMap<>();
    final List<String> timeline = new ArrayList<>();
    final Set<UUID> ready = new HashSet<>();
    final Map<UUID, Integer> onHand = new HashMap<>();
    boolean aNotStocked;
    boolean bankDeclines, bankResponseLost, commitResponseLost, missingPickup, stockUnavailable, reserveBDeclines, lostDelivery, holdHistory;
    int transferCalls, deliveryCalls, commitCalls, readyCalls, queryTransfers;
    ProtocolFixture() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); server.setExecutor(threads); server.createContext("/", this::handle); server.start(); reset();
    }
    String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    synchronized void reset() {
        reserves.clear(); reserveWarehouse.clear(); reservationStates.clear(); transfers.clear(); requests.clear(); timeline.clear(); ready.clear();
        aNotStocked = false; onHand.clear(); onHand.put(A, 4); onHand.put(B, 7);
        bankDeclines = bankResponseLost = commitResponseLost = missingPickup = stockUnavailable = reserveBDeclines = lostDelivery = holdHistory = false;
        transferCalls = deliveryCalls = commitCalls = readyCalls = queryTransfers = 0;
    }
    private synchronized void handle(HttpExchange exchange) throws java.io.IOException {
        try {
            if (!"Bearer p04-contract-test-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) { respond(exchange, 401, Map.of()); return; }
            String path = exchange.getRequestURI().getPath(), method = exchange.getRequestMethod();
            byte[] body = exchange.getRequestBody().readAllBytes();
            if (path.startsWith("/a/") || path.startsWith("/b/")) {
                UUID warehouse = path.startsWith("/a/") ? A : B; String local = path.substring(2);
                if (local.startsWith("/internal/v1/stock/")) {
                    if (stockUnavailable) { respond(exchange, 503, Map.of()); return; }
                    if (aNotStocked && warehouse.equals(A)) { respond(exchange, 404, Map.of("errorCode", "PRODUCT_NOT_STOCKED", "message", "Not stocked", "timestamp", Instant.now().toString())); return; }
                    UUID product = UUID.fromString(local.substring(local.lastIndexOf('/') + 1));
                    int reserved = reserves.entrySet().stream().filter(e -> warehouse.equals(reserveWarehouse.get(e.getKey())) && reservationStates.get(e.getKey()) == ReservationState.RESERVED).mapToInt(e -> e.getValue().getQuantity()).sum();
                    respond(exchange, 200, new StockSnapshot(warehouse, product, onHand.get(warehouse), reserved, onHand.get(warehouse) - reserved, 1)); return;
                }
                String tail = local.substring("/internal/v1/reservations/".length()); UUID reserveId = UUID.fromString(tail.split("/")[0]);
                if (method.equals("GET")) {
                    if (!reserves.containsKey(reserveId)) { respond(exchange, 404, Map.of()); return; }
                    respond(exchange, 200, reservation(reserveId, reserveId)); return;
                }
                if (!tail.contains("/")) {
                    var command = mapper.readValue(body, ReservationCommand.class);
                    int occupied = reserves.entrySet().stream().filter(e -> warehouse.equals(reserveWarehouse.get(e.getKey())) && reservationStates.get(e.getKey()) == ReservationState.RESERVED).mapToInt(e -> e.getValue().getQuantity()).sum();
                    if (reserveBDeclines && warehouse.equals(B) || onHand.get(warehouse) - occupied < command.getQuantity()) {
                        respond(exchange, 409, new ReservationResult(command.getOperationId(), OperationStatus.DECLINED, ReservationState.UNKNOWN, null, null, "NO_STOCK")); return;
                    }
                    reserves.putIfAbsent(command.getOperationId(), command); reserveWarehouse.putIfAbsent(command.getOperationId(), warehouse); reservationStates.putIfAbsent(command.getOperationId(), ReservationState.RESERVED);
                    timeline.add("RESERVE:" + warehouse); respond(exchange, 200, reservation(reserveId, reserveId)); return;
                }
                if (!tail.endsWith("/commit")) throw new IllegalStateException("Unexpected fixture operation.");
                var command = mapper.readValue(body, InventoryOperationCommand.class);
                var request = requests.values().stream().filter(r -> r.getOrderId().equals(command.getOrderId())).findFirst().orElseThrow();
                boolean paid = transfers.values().stream().anyMatch(t -> t.getStatus() == OperationStatus.SUCCEEDED && t.getMoney() != null);
                if (!paid || missingPickup || !reserveId.equals(command.getReserveOperationId())) throw new IllegalStateException("Commit occurred before payment/pickup evidence.");
                commitCalls++; timeline.add("COMMIT:" + warehouse);
                if (reservationStates.get(reserveId) != ReservationState.COMMITTED) { onHand.put(warehouse, onHand.get(warehouse) - reserves.get(reserveId).getQuantity()); reservationStates.put(reserveId, ReservationState.COMMITTED); }
                if (commitResponseLost && warehouse.equals(B)) { commitResponseLost = false; respond(exchange, 503, Map.of()); return; }
                respond(exchange, 200, reservation(reserveId, command.getOperationId())); return;
            }
            if (path.startsWith("/internal/v1/transfers/")) {
                UUID id = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
                if (method.equals("GET")) { queryTransfers++; if (!transfers.containsKey(id)) respond(exchange, 404, Map.of()); else respond(exchange, 200, transfers.get(id)); return; }
                var command = mapper.readValue(body, TransferCommand.class); transferCalls++; timeline.add("PAYMENT");
                int reserved = reserves.values().stream().filter(r -> r.getOrderId().equals(command.getOrderRef())).mapToInt(ReservationCommand::getQuantity).sum();
                if (reserved <= 0 || command.getMoney().getAmount().compareTo(new java.math.BigDecimal("12.50").multiply(java.math.BigDecimal.valueOf(reserved))) != 0) throw new IllegalStateException("Payment before complete reservation or with wrong amount.");
                var result = new TransferResult(id, bankDeclines ? OperationStatus.DECLINED : OperationStatus.SUCCEEDED, bankDeclines ? null : "tx-" + id, command.getMoney(), bankDeclines ? "INSUFFICIENT_FUNDS" : null);
                transfers.putIfAbsent(id, result);
                if (bankResponseLost) { bankResponseLost = false; respond(exchange, 503, Map.of()); return; }
                respond(exchange, bankDeclines ? 409 : 200, transfers.get(id)); return;
            }
            if (path.startsWith("/internal/v1/deliveries/")) {
                String tail = path.substring("/internal/v1/deliveries/".length()); UUID id = UUID.fromString(tail.split("/")[0]);
                if (method.equals("GET") && tail.endsWith("/events")) {
                    long after = Long.parseLong(exchange.getRequestURI().getQuery().split("=")[1]);
                    respond(exchange, 200, (holdHistory ? List.<DeliveryStageChanged>of() : history(id)).stream().filter(e -> e.getSequence() > after).toList()); return;
                }
                if (method.equals("GET")) { if (!requests.containsKey(id)) respond(exchange, 404, Map.of()); else respond(exchange, 200, receipt(id)); return; }
                if (tail.endsWith("/inventory-ready")) {
                    var command = mapper.readValue(body, DeliveryControlCommand.class); var request = requests.get(id);
                    if (request == null || request.getPickups().stream().anyMatch(p -> reservationStates.entrySet().stream().noneMatch(e -> ("reserve-" + e.getKey()).equals(p.getReservationRef()) && e.getValue() == ReservationState.COMMITTED))) throw new IllegalStateException("Pickup released before all commits.");
                    if (command.getReservationRefs().size() != request.getPickups().size()) throw new IllegalStateException("Incomplete ready evidence.");
                    ready.add(id); readyCalls++; timeline.add("READY"); respond(exchange, 200, receipt(id)); return;
                }
                var request = mapper.readValue(body, DeliveryRequest.class);
                if (transfers.values().stream().noneMatch(t -> t.getStatus() == OperationStatus.SUCCEEDED)) throw new IllegalStateException("Delivery before confirmed payment.");
                requests.putIfAbsent(id, request); deliveryCalls++; timeline.add("DELIVERY"); respond(exchange, 200, receipt(id)); return;
            }
            respond(exchange, 404, Map.of());
        } catch (Exception exception) { respond(exchange, 500, Map.of("fixtureError", exception.getClass().getSimpleName())); }
        finally { exchange.close(); }
    }
    private ReservationResult reservation(UUID reserve, UUID operation) { return new ReservationResult(operation, OperationStatus.SUCCEEDED, reservationStates.get(reserve), "reserve-" + reserve, reserves.get(reserve).getQuantity(), null); }
    private DeliveryReceipt receipt(UUID request) { return new DeliveryReceipt(request, OperationStatus.SUCCEEDED, "delivery-" + request, !missingPickup, missingPickup ? null : Instant.parse("2026-10-15T00:00:00Z"), DeliveryStage.REQUEST_RECEIVED, null); }
    synchronized List<DeliveryStageChanged> history(UUID request) {
        var delivery = requests.get(request); if (delivery == null || !ready.contains(request)) return List.of();
        List<DeliveryStageChanged> events = new ArrayList<>();
        var stages = List.of(DeliveryStage.REQUEST_RECEIVED, DeliveryStage.PICKED_UP, DeliveryStage.IN_TRANSIT, lostDelivery ? DeliveryStage.LOST : DeliveryStage.DELIVERED);
        for (int i = 0; i < stages.size(); i++) events.add(new DeliveryStageChanged(UUID.nameUUIDFromBytes((request + ":" + i).getBytes(StandardCharsets.UTF_8)), request, delivery.getOrderId(), "delivery-" + request, i + 1, stages.get(i), Instant.parse("2026-10-15T00:00:00Z").plusSeconds(i * 5), true, null));
        return events;
    }
    private void respond(HttpExchange exchange, int status, Object value) throws java.io.IOException { byte[] bytes = mapper.writeValueAsBytes(value); exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.sendResponseHeaders(status, bytes.length); exchange.getResponseBody().write(bytes); }
    public void close() { server.stop(0); threads.shutdownNow(); }
}
