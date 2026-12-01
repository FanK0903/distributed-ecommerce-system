package edu.team.harbor.integration.full;

import com.fasterxml.jackson.databind.*;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.StoreApplication;
import edu.team.harbor.bank.BankApplication;
import edu.team.harbor.warehouse.WarehouseApplication;
import edu.team.harbor.delivery.DeliveryApplication;
import edu.team.harbor.email.EmailApplication;
import edu.team.harbor.store.catalog.model.Product;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import edu.team.harbor.bank.repository.*;
import edu.team.harbor.bank.model.TransactionRecord;
import edu.team.harbor.warehouse.repository.StockItemRepository;
import edu.team.harbor.warehouse.model.StockItem;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.DriverManager;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

/** Existing thirteen acceptance cases; shared fixture also supports opt-in challenges. */
@Tag("full-system") @TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FullSystemTest extends AbstractFullSystemFixture {
    @Test @Order(1) void actualSingleWarehouseOrderDeliversAndNotifies() throws Exception {
        UUID product = product(4, 7); BigDecimal before = balance(); UUID order = create(customer, product, 6);
        completed(order); assertEquals(1, allocations(order).size()); assertEquals(B, allocations(order).get(0).getWarehouseId());
        assertStock(product, 4, 1); assertEquals(0, before.subtract(new BigDecimal("6.00")).compareTo(balance()));
        assertEquals(1, successfulPayments(order)); record("01-single-warehouse", order);
    }
    @Test @Order(2) void actualMultiWarehouseOrderUsesOnePaymentAndDelivery() throws Exception {
        UUID product = product(4, 7); UUID order = create(customer, product, 9); completed(order);
        assertEquals(2, allocations(order).size()); assertStock(product, 0, 2); assertEquals(1, successfulPayments(order));
        assertEquals(1, plans(order)); record("02-multi-warehouse", order);
    }
    @Test @Order(3) void absentProductAndKnownShortageCancelAndNotify() throws Exception {
        UUID product = product(-1, 3); BigDecimal before = balance(); UUID order = create(customer, product, 4); cancelled(order);
        assertEquals(0, successfulPayments(order)); assertEquals(0, plans(order)); assertEquals(0, before.compareTo(balance()));
        assertTrue(bean("store", StockObservationRepository.class).findByOrderIdOrderByWarehouseIdAsc(order).stream().anyMatch(o -> "PRODUCT_NOT_STOCKED".equals(o.getErrorCode())));
        record("03-absent-product-shortage", order);
    }
    @Test @Order(4) void absentProductDoesNotBlockHealthyWarehouse() throws Exception {
        UUID product = product(-1, 3); UUID order = create(customer, product, 2); completed(order);
        assertEquals(B, allocations(order).get(0).getWarehouseId()); assertEquals(1, stock("warehouse_b", product).getOnHand());
        record("04-absent-product-available", order);
    }
    @Test @Order(5) void realBankDeclineReleasesReservations() throws Exception {
        UUID product = product(4, 7); UUID order = create(poorCustomer, product, 6); cancelled(order);
        assertEquals(0, successfulPayments(order)); assertEquals(0, plans(order)); assertStock(product, 4, 7);
        record("05-bank-decline", order);
    }
    @Test @Order(6) void s1CommittedResponseLossReconcilesOriginalPayment() throws Exception {
        bankLink.armed.set(true); int droppedBefore = bankLink.dropped.get(); UUID product = product(4, 7);
        BigDecimal before = balance(); UUID order = create(customer, product, 2);
        try {
            await(() -> bankLink.dropped.get() == droppedBefore + 1 && unknownPayment(order), 30, "Committed Bank response must be hidden from Store");
            assertEquals(1, successfulPayments(order)); assertEquals(0, plans(order));
            Files.writeString(evidence.resolve("s1-unknown-boundary.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("orderId", order, "storePaymentUnknown", true, "successfulBankPayments", successfulPayments(order), "deliveryPlans", plans(order), "hiddenCommittedResponses", bankLink.dropped.get())));
            assertEquals(0, before.subtract(new BigDecimal("2.00")).compareTo(balance()));
            assertEquals(200, customer.client().send(HttpRequest.newBuilder(storeUri("/products")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally { bankLink.hold = false; bankLink.armed.set(false); }
        completed(order); assertEquals(1, successfulPayments(order)); assertEquals(1, plans(order));
        record("06-s1-committed-response-loss", order);
    }
    @Test @Order(7) void cancellationDuringUnknownPaymentRefundsExactlyOnce() throws Exception {
        bankLink.armed.set(true); UUID product = product(4, 7); BigDecimal before = balance(); UUID order = create(customer, product, 2);
        try {
            await(() -> bankLink.hold && unknownPayment(order), 30, "Payment unknown before cancellation");
            assertEquals(202, mutate(customer, "/api/v1/orders/" + order + "/cancellation", "{}").statusCode());
        } finally { bankLink.hold = false; bankLink.armed.set(false); }
        cancelled(order); assertEquals(1, successfulPayments(order));
        assertEquals(1, transactions(order).stream().filter(t -> t.getType() == TransactionRecord.Type.REFUND && t.getStatus() == OperationStatus.SUCCEEDED).count());
        assertEquals(0, before.compareTo(balance())); assertStock(product, 4, 7); assertEquals(0, plans(order));
        record("07-cancel-unknown-payment", order);
    }
    @Test @Order(8) void deterministicLossRestoresStockAndRefunds() throws Exception {
        policy("PICKED_UP", 400); UUID product = product(4, 7); BigDecimal before = balance(); UUID order = create(customer, product, 2);
        try { cancelled(order); assertEquals(0, before.compareTo(balance())); assertStock(product, 4, 7);
            assertEquals(DeliveryStage.LOST, bean("delivery", edu.team.harbor.delivery.repository.DeliveryPlanRepository.class).findAll().stream().filter(p -> p.getOrderId().equals(order)).findFirst().orElseThrow().getStage());
            record("08-loss-refund-restoration", order);
        } finally { policy(null, 400); }
    }
    @Test @Order(9) void s2EmailOfflineDoesNotPreventRealOrderDelivery() throws Exception {
        stop("email"); UUID product = product(4, 7); UUID order = create(customer, product, 2);
        try {
            await(() -> orderState(order) == OrderStatus.COMPLETED, 100, "Real order must deliver with Email stopped: " + order);
            assertEquals(3, notices(order).size()); assertTrue(notices(order).stream().allMatch(n -> n.getStatus() == NotificationStatus.PENDING));
            await(() -> Objects.requireNonNull(broker.getQueueInfo("harbor.email.send.v1")).getMessageCount() >= 3, 25, "Store Outbox publishes the three durable pending commands");
            long backlog = Objects.requireNonNull(broker.getQueueInfo("harbor.email.send.v1")).getMessageCount(); assertTrue(backlog >= 3);
            Files.writeString(evidence.resolve("s2-offline-boundary.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("orderId", order, "emailProcessStopped", true, "storeStatus", orderState(order), "pendingNotifications", notices(order).size(), "brokerBacklog", backlog)));
            assertEquals(1, successfulPayments(order)); assertStock(product, 2, 7);
        } finally { start("email"); }
        sent(order, 3); record("09-s2-email-offline-real-delivery", order);
    }
    @Test @Order(10) void lateCancellationIsRejected() throws Exception {
        policy(null, 1500); UUID product = product(4, 7); UUID order = create(customer, product, 2);
        try {
            await(() -> plans(order) == 1, 60, "Delivery accepted");
            assertEquals(409, mutate(customer, "/api/v1/orders/" + order + "/cancellation", "{}").statusCode());
            completed(order); record("10-late-cancel-rejected", order);
        } finally { policy(null, 400); }
    }
    @Test @Order(11) void providerAndStoreRestartsRetainStateAndCustomerSession() throws Exception {
        UUID product = product(4, 7); UUID order = create(customer, product, 2); completed(order);
        var paid = transactions(order).stream().filter(t -> t.getType() == TransactionRecord.Type.PAYMENT).findFirst().orElseThrow();
        for (String name : List.of("warehouse_a", "warehouse_b", "bank", "delivery", "store")) { stop(name); start(name); }
        assertEquals(200, customer.client().send(HttpRequest.newBuilder(storeUri("/api/v1/orders/" + order)).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(paid.getTransactionRef(), mapper.readTree(internal("bank", "/internal/v1/transfers/" + paid.getOperationId(), null).body()).path("transactionRef").asText());
        assertStock(product, 2, 7); assertEquals(1, plans(order)); assertEquals(1, successfulPayments(order)); record("11-process-restarts", order);
    }
    @Test @Order(12) void earlyCancellationBeforeWorkersSendDoesNotCharge() throws Exception {
        stop("store"); pauseStoreWorkflow = true; start("store");
        UUID product = product(4, 7); BigDecimal before = balance(); UUID order;
        try {
            order = create(customer, product, 2);
            assertEquals(202, mutate(customer, "/api/v1/orders/" + order + "/cancellation", "{}").statusCode());
        } finally { stop("store"); pauseStoreWorkflow = false; start("store"); }
        cancelled(order); assertEquals(0, successfulPayments(order)); assertEquals(0, plans(order));
        assertEquals(0, before.compareTo(balance())); assertStock(product, 4, 7); record("12-early-cancellation", order);
    }
    @Test @Order(13) void originalMessagesCanBeRedeliveredWithoutBusinessEffects() throws Exception {
        UUID product = product(4, 7); UUID order = create(customer, product, 2); completed(order);
        var template = new org.springframework.amqp.rabbit.core.RabbitTemplate(connection);
        var event = bean("delivery", edu.team.harbor.delivery.repository.DeliveryEventRepository.class).findAll().stream().filter(e -> e.getOrderId().equals(order)).findFirst().orElseThrow();
        var properties = new org.springframework.amqp.core.MessageProperties(); properties.setMessageId(event.getEventId().toString()); properties.setContentType("application/json");
        properties.setDeliveryMode(org.springframework.amqp.core.MessageDeliveryMode.PERSISTENT);
        template.send(MessageTypes.EVENTS_EXCHANGE, MessageTypes.DELIVERY_STAGE_CHANGED, new org.springframework.amqp.core.Message(event.getEnvelopeJson().getBytes(StandardCharsets.UTF_8), properties));
        var original = bean("store", edu.team.harbor.store.messaging.repository.OutboxMessageRepository.class).findAll().stream().filter(o -> order.toString().equals(o.getCorrelationId())).findFirst().orElseThrow();
        properties = new org.springframework.amqp.core.MessageProperties(); properties.setMessageId(original.getMessageId().toString()); properties.setContentType("application/json"); properties.setDeliveryMode(org.springframework.amqp.core.MessageDeliveryMode.PERSISTENT);
        template.send(MessageTypes.EVENTS_EXCHANGE, MessageTypes.NOTIFICATION_SEND, new org.springframework.amqp.core.Message(Base64.getDecoder().decode(original.getBodyBase64()), properties));
        await(() -> settledEmailCommands(original.getMessageId()) >= 2, 20, "Original notification redelivery must actually settle");
        sent(order, 3); assertEquals(3, notices(order).size()); assertEquals(1, successfulPayments(order)); assertStock(product, 2, 7);
        record("13-original-message-redelivery", order);
    }
}
