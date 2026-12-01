package edu.team.harbor.store.order.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.*;
import edu.team.harbor.store.order.model.SagaStep;
import edu.team.harbor.store.order.service.port.*;
import edu.team.harbor.store.messaging.config.MessagingConfig;
import edu.team.harbor.store.messaging.service.InboxTransactionService;
import org.springframework.stereotype.Service;
import org.slf4j.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class NormalOrderCoordinator {
    private static final Logger log = LoggerFactory.getLogger(NormalOrderCoordinator.class);
    private final NormalOrderTransactionService transactions;
    private final WarehousePort warehouse;
    private final DeliveryPort delivery;
    private final InboxTransactionService inbox;
    private final PayloadCodec codec;
    public NormalOrderCoordinator(NormalOrderTransactionService transactions, WarehousePort warehouse, DeliveryPort delivery, InboxTransactionService inbox, PayloadCodec codec) {
        this.transactions = transactions; this.warehouse = warehouse; this.delivery = delivery; this.inbox = inbox; this.codec = codec;
    }
    public boolean workOne() {
        var next = transactions.claimNext(); if (next.isEmpty()) return false;
        var claim = next.get(); String previous = MDC.get(CorrelationIdFilter.ATTRIBUTE); String error = null;
        try {
            MDC.put(CorrelationIdFilter.ATTRIBUTE, claim.orderId().toString());
            if (claim.needsStock()) {
                List<NormalOrderTransactionService.StockResult> results = new ArrayList<>();
                for (UUID id : claim.warehouses()) {
                    try { results.add(new NormalOrderTransactionService.StockResult(id, warehouse.queryStock(id, claim.productId()), null)); }
                    catch (edu.team.harbor.store.order.integration.RemoteCallException exception) {
                        String reason = exception.getKind() == edu.team.harbor.store.order.integration.RemoteCallException.Kind.PRODUCT_NOT_STOCKED
                                ? "PRODUCT_NOT_STOCKED" : "STOCK_QUERY_UNKNOWN";
                        results.add(new NormalOrderTransactionService.StockResult(id, null, reason));
                    }
                    catch (RuntimeException exception) { results.add(new NormalOrderTransactionService.StockResult(id, null, "STOCK_QUERY_UNKNOWN")); }
                }
                transactions.plan(claim, results);
            } else {
                boolean tracking = transactions.progress(claim);
                if (tracking) {
                    for (var event : delivery.listDeliveryEvents(claim.requestId(), claim.afterSequence())) {
                        var envelope = new MessageEnvelope<>(UUID.nameUUIDFromBytes((event.getEventId() + ":history").getBytes(StandardCharsets.UTF_8)),
                                MessageTypes.DELIVERY_STAGE_CHANGED, 1, "harbor-delivery", claim.orderId().toString(), null, event.getOccurredAt(), event);
                        inbox.process(MessagingConfig.DELIVERY_QUEUE, codec.json(envelope).getBytes(StandardCharsets.UTF_8), envelope.getMessageId().toString());
                    }
                    transactions.progress(claim);
                }
            }
        } catch (RuntimeException exception) { error = "NORMAL_ORDER_STEP_UNCONFIRMED"; log.warn("eventType=NORMAL_ORDER_WAIT orderId={} step={} reason={} failureType={}", claim.orderId(), claim.step(), error, exception.getClass().getSimpleName()); }
        finally { transactions.release(claim, error); if (previous == null) MDC.remove(CorrelationIdFilter.ATTRIBUTE); else MDC.put(CorrelationIdFilter.ATTRIBUTE, previous); }
        return true;
    }
}
