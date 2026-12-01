package edu.team.harbor.store.p03;

import com.sun.net.httpserver.HttpServer;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.*;
import edu.team.harbor.store.order.integration.*;
import org.junit.jupiter.api.*;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RemoteClientTest {
    HttpServer server;
    ExecutorService executor;
    ObjectMapper mapper;
    PayloadCodec codec;
    IntegrationProperties properties;
    RemoteHttpClient http;
    BankClient bank;
    volatile String response;
    volatile int status = 200;
    volatile long delay;
    volatile String auth, path, body;
    LocalValidatorFactoryBean validator;
    @BeforeEach
    void setup() throws Exception {
        mapper = new ObjectMapper().findAndRegisterModules();
        mapper.enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        validator = new LocalValidatorFactoryBean(); validator.afterPropertiesSet(); codec = new PayloadCodec(mapper, validator);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); executor = Executors.newCachedThreadPool(); server.setExecutor(executor);
        server.createContext("/", exchange -> {
            auth = exchange.getRequestHeaders().getFirst("Authorization"); path = exchange.getRequestURI().toString();
            body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try {
                if (delay > 0) Thread.sleep(delay);
                byte[] bytes = (response == null ? "{}" : response).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.sendResponseHeaders(status, bytes.length); exchange.getResponseBody().write(bytes);
            } catch (Exception ignored) { } finally { exchange.close(); }
        }); server.start();
        properties = new IntegrationProperties(); properties.setServiceToken("test-only-token");
        properties.setBankBaseUrl(URI.create("http://127.0.0.1:" + server.getAddress().getPort())); properties.setDeliveryBaseUrl(properties.getBankBaseUrl());
        http = new RemoteHttpClient(properties, mapper, codec); bank = new BankClient(http, properties);
    }
    @AfterEach void close() { server.stop(0); executor.shutdownNow(); validator.close(); }
    TransferCommand transfer() { return new TransferCommand(UUID.randomUUID(), UUID.randomUUID(), "customer-account", "store-account", new Money(new BigDecimal("25.00"), "AUD")); }
    @Test void stablePutAndBearerAuthentication() throws Exception {
        var command = transfer(); response = mapper.writeValueAsString(new TransferResult(command.getOperationId(), OperationStatus.SUCCEEDED, "tx-1", command.getMoney(), null));
        assertEquals(OperationStatus.SUCCEEDED, bank.transferFunds(command).getStatus()); String original = body;
        assertEquals(OperationStatus.SUCCEEDED, bank.transferFunds(command).getStatus());
        assertEquals(original, body); assertEquals("Bearer test-only-token", auth); assertEquals("/internal/v1/transfers/" + command.getOperationId(), path);
    }
    @Test void declinedAndPendingAreDistinct() throws Exception {
        var command = transfer(); status = 409;
        response = mapper.writeValueAsString(new TransferResult(command.getOperationId(), OperationStatus.DECLINED, null, null, "INSUFFICIENT_FUNDS"));
        assertEquals(OperationStatus.DECLINED, bank.transferFunds(command).getStatus()); status = 202;
        response = mapper.writeValueAsString(new TransferResult(command.getOperationId(), OperationStatus.PENDING, null, null, null));
        assertEquals(OperationStatus.PENDING, bank.transferFunds(command).getStatus());
    }
    @Test void notFoundAndUnavailableNeverBecomeDeclined() {
        status = 404; assertEquals(RemoteCallException.Kind.NOT_FOUND, assertThrows(RemoteCallException.class, () -> bank.queryTransfer(UUID.randomUUID())).getKind());
        status = 503; assertEquals(RemoteCallException.Kind.UNKNOWN, assertThrows(RemoteCallException.class, () -> bank.transferFunds(transfer())).getKind());
    }
    @Test void confirmedProductAbsenceIsScopedToStockQuery() {
        status = 404; response = "{\"errorCode\":\"PRODUCT_NOT_STOCKED\",\"message\":\"Not stocked\",\"timestamp\":\"2026-10-22T00:00:00Z\"}";
        assertEquals(RemoteCallException.Kind.PRODUCT_NOT_STOCKED, assertThrows(RemoteCallException.class,
                () -> http.queryStock(properties.getBankBaseUrl(), "/internal/v1/stock/" + UUID.randomUUID(), StockSnapshot.class, v -> {})).getKind());
        assertEquals(RemoteCallException.Kind.NOT_FOUND, assertThrows(RemoteCallException.class, () -> bank.queryTransfer(UUID.randomUUID())).getKind());
        for (String malformed : List.of("<html>404</html>", "{}", "{\"errorCode\":\"OTHER\"}",
                "{\"errorCode\":\"PRODUCT_NOT_STOCKED\",\"message\":\"Not stocked\",\"timestamp\":\"invalid\"}",
                "{\"errorCode\":\"OTHER\",\"errorCode\":\"PRODUCT_NOT_STOCKED\",\"message\":\"Not stocked\",\"timestamp\":\"2026-10-22T00:00:00Z\"}",
                "{\"errorCode\":\"PRODUCT_NOT_STOCKED\",\"message\":\"Not stocked\",\"timestamp\":\"2026-10-22T00:00:00Z\"} {}")) {
            response = malformed;
            assertEquals(RemoteCallException.Kind.NOT_FOUND, assertThrows(RemoteCallException.class,
                    () -> http.queryStock(properties.getBankBaseUrl(), "/internal/v1/stock/" + UUID.randomUUID(), StockSnapshot.class, v -> {})).getKind());
        }
    }
    @Test void timeoutProducesUnknown() {
        properties.setReadTimeout(Duration.ofMillis(100)); delay = 500;
        bank = new BankClient(new RemoteHttpClient(properties, mapper, codec), properties);
        assertEquals(RemoteCallException.Kind.UNKNOWN, assertThrows(RemoteCallException.class, () -> bank.transferFunds(transfer())).getKind());
    }
    @Test void mismatchedIdsAmountsAndMalformedBodiesAreRejected() throws Exception {
        var command = transfer(); response = mapper.writeValueAsString(new TransferResult(UUID.randomUUID(), OperationStatus.SUCCEEDED, "tx", command.getMoney(), null));
        assertEquals(RemoteCallException.Kind.PROTOCOL, assertThrows(RemoteCallException.class, () -> bank.transferFunds(command)).getKind());
        response = mapper.writeValueAsString(new TransferResult(command.getOperationId(), OperationStatus.SUCCEEDED, "tx", new Money(new BigDecimal("1.00"), "AUD"), null));
        assertThrows(RemoteCallException.class, () -> bank.transferFunds(command)); response = "not-json";
        assertThrows(RemoteCallException.class, () -> bank.transferFunds(command));
    }
    @Test void missingTokenAndTransactionAreRejectedBeforeNetworkCall() {
        properties.setServiceToken(""); assertEquals(RemoteCallException.Kind.CONFIGURATION, assertThrows(RemoteCallException.class, () -> bank.transferFunds(transfer())).getKind());
        properties.setServiceToken("test-only-token"); TransactionSynchronizationManager.setActualTransactionActive(true);
        try { assertThrows(IllegalStateException.class, () -> bank.transferFunds(transfer())); } finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
        assertNull(auth);
    }
    @Test void warehousePathsAndStateValidationMatchContracts() throws Exception {
        UUID warehouse = UUID.randomUUID(), product = UUID.randomUUID(), order = UUID.randomUUID(), id = UUID.randomUUID(), reserve = UUID.randomUUID();
        var addresses = mock(WarehouseAddressService.class); when(addresses.resolve(warehouse)).thenReturn(properties.getBankBaseUrl());
        var client = new WarehouseClient(http, addresses);
        response = mapper.writeValueAsString(new StockSnapshot(warehouse, product, 10, 2, 8, 1)); assertEquals(8, client.queryStock(warehouse, product).getAvailable());
        var command = new InventoryOperationCommand(id, order, reserve, "reserve-ref", "COMMIT", false);
        response = mapper.writeValueAsString(new ReservationResult(id, OperationStatus.SUCCEEDED, ReservationState.COMMITTED, "reserve-ref", 2, null));
        assertEquals(ReservationState.COMMITTED, client.commitReservation(warehouse, command).getState()); assertEquals("/internal/v1/reservations/" + reserve + "/commit", path);
        response = mapper.writeValueAsString(new ReservationResult(id, OperationStatus.SUCCEEDED, ReservationState.RESERVED, "reserve-ref", 2, null));
        assertThrows(RemoteCallException.class, () -> client.commitReservation(warehouse, command));
    }
    @Test void deliveryHistoryValidatesIdentityOrderAndQueryParameter() throws Exception {
        var client = new DeliveryClient(http, properties, mapper, codec); UUID request = UUID.randomUUID(), order = UUID.randomUUID();
        var first = new DeliveryStageChanged(UUID.randomUUID(), request, order, "delivery-1", 2, DeliveryStage.PICKED_UP, Instant.now(), true, null);
        response = mapper.writeValueAsString(List.of(first)); assertEquals(1, client.listDeliveryEvents(request, 1).size()); assertTrue(path.endsWith("/events?afterSequence=1"));
        response = mapper.writeValueAsString(List.of(first, first)); assertThrows(RemoteCallException.class, () -> client.listDeliveryEvents(request, 1));
    }
}
