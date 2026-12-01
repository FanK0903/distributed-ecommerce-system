package edu.team.harbor.store.order.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.*;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.messaging.model.DeliveryEventRecord;
import edu.team.harbor.store.messaging.repository.DeliveryEventRecordRepository;
import edu.team.harbor.store.notification.service.NotificationService;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

// Classroom Service/Repository transactions, adapted to short persisted Saga steps.
@Service
public class NormalOrderTransactionService {
    private final StoreOrderRepository orders;
    private final OrderSagaRepository sagas;
    private final WarehouseRegistryRepository warehouses;
    private final OrderAllocationRepository allocations;
    private final StockObservationRepository observations;
    private final OrderDeliveryAddressRepository addresses;
    private final PaymentRecordRepository payments;
    private final DeliveryRecordRepository deliveries;
    private final ExternalOperationRepository operations;
    private final DeliveryEventRecordRepository events;
    private final OrderHistoryRepository history;
    private final WorkflowTransactionService workflow;
    private final WarehouseAllocationService allocator;
    private final NotificationService notifications;
    private final PayloadCodec codec;
    private final InfrastructureProperties policy;
    private final NormalOrderProperties properties;
    public NormalOrderTransactionService(StoreOrderRepository orders, OrderSagaRepository sagas, WarehouseRegistryRepository warehouses,
            OrderAllocationRepository allocations, StockObservationRepository observations, OrderDeliveryAddressRepository addresses,
            PaymentRecordRepository payments, DeliveryRecordRepository deliveries, ExternalOperationRepository operations,
            DeliveryEventRecordRepository events, OrderHistoryRepository history, WorkflowTransactionService workflow,
            WarehouseAllocationService allocator, NotificationService notifications, PayloadCodec codec,
            InfrastructureProperties policy, NormalOrderProperties properties) {
        this.orders = orders; this.sagas = sagas; this.warehouses = warehouses; this.allocations = allocations; this.observations = observations;
        this.addresses = addresses; this.payments = payments; this.deliveries = deliveries; this.operations = operations; this.events = events;
        this.history = history; this.workflow = workflow; this.allocator = allocator; this.notifications = notifications; this.codec = codec; this.policy = policy; this.properties = properties;
    }
    @Transactional
    public Optional<Claim> claimNext() {
        var now = Instant.now();
        var due = sagas.normalDue(now, PageRequest.of(0, 1)); if (due.isEmpty()) return Optional.empty();
        UUID orderId = due.get(0); var order = orders.findByIdForUpdate(orderId).orElseThrow(); var saga = sagas.findByOrderIdForUpdate(orderId).orElseThrow();
        if (!normal(saga.getStep()) || saga.getNextAttemptAt().isAfter(now) || (saga.getLeaseUntil() != null && saga.getLeaseUntil().isAfter(now)) || order.isCancelRequested()) return Optional.empty();
        if (addresses.findByOrderId(orderId).isEmpty()) { review(saga, "ADDRESS_DETAILS_REQUIRED"); return Optional.empty(); }
        if (order.getTotalAmount().signum() <= 0) { review(saga, "POSITIVE_PAYMENT_REQUIRED"); return Optional.empty(); }
        String token = UUID.randomUUID().toString(); saga.setLeaseOwner(token); saga.setLeaseUntil(now.plus(policy.getLeaseDuration())); saga.setAttempts(saga.getAttempts() + 1);
        boolean scan = saga.getStep() == SagaStep.RESERVING && allocations.findByOrderIdOrderByWarehouseIdAsc(orderId).isEmpty();
        var ids = scan ? warehouses.findByEnabledTrueOrderByCodeAsc().stream().map(WarehouseRegistry::getWarehouseId).sorted().toList() : List.<UUID>of();
        var delivery = deliveries.findByOrderId(orderId);
        return Optional.of(new Claim(orderId, token, saga.getStep(), order.getProduct().getId(), scan, ids,
                delivery.map(DeliveryRecord::getRequestId).orElse(null), delivery.map(DeliveryRecord::getLastSequence).orElse(0L)));
    }
    @Transactional
    public void plan(Claim claim, List<StockResult> results) {
        var order = orders.findByIdForUpdate(claim.orderId()).orElseThrow(); var saga = locked(claim);
        if (order.isCancelRequested() || saga.getStep() != SagaStep.RESERVING || !allocations.findByOrderIdOrderByWarehouseIdAsc(order.getId()).isEmpty()) return;
        if (claim.warehouses().isEmpty()) { review(saga, "WAREHOUSES_NOT_CONFIGURED"); return; }
        if (results.size() != claim.warehouses().size() || !new HashSet<>(claim.warehouses()).equals(results.stream().map(StockResult::warehouseId).collect(java.util.stream.Collectors.toSet()))) throw new IllegalArgumentException("Incomplete stock scan.");
        Map<UUID, Integer> known = new TreeMap<>(); boolean unknown = false;
        for (var result : results) {
            var row = observations.findByOrderIdOrderByWarehouseIdAsc(order.getId()).stream().filter(o -> o.getWarehouseId().equals(result.warehouseId())).findFirst().orElseGet(StockObservation::new);
            row.setOrder(order); row.setWarehouseId(result.warehouseId()); row.setObservedAt(Instant.now()); row.setErrorCode(result.errorCode());
            if (result.snapshot() != null) {
                var stock = result.snapshot(); codec.validate(stock);
                if (!stock.getWarehouseId().equals(result.warehouseId()) || !stock.getProductId().equals(order.getProduct().getId())) throw new IllegalArgumentException("Stock identity mismatch.");
                row.setAvailable(stock.getAvailable()); row.setOnHand(stock.getOnHand()); row.setReserved(stock.getReserved()); known.put(result.warehouseId(), stock.getAvailable());
            } else if ("PRODUCT_NOT_STOCKED".equals(result.errorCode())) {
                // A confirmed absence contributes no stock; no warehouse version or physical count is invented.
                known.put(result.warehouseId(), 0); row.setAvailable(0); row.setOnHand(null); row.setReserved(null);
            } else { unknown = true; row.setAvailable(null); row.setOnHand(null); row.setReserved(null); }
            observations.save(row);
        }
        var selected = allocator.allocate(order.getQuantity(), known);
        if (selected.isEmpty()) {
            if (!unknown) fail(order, saga, "INSUFFICIENT_STOCK");
            else if (saga.getAttempts() >= policy.getMaxAttempts()) review(saga, "STOCK_QUERY_REQUIRES_REVIEW");
            else saga.setLastErrorCode("STOCK_QUERY_UNKNOWN");
            return;
        }
        for (var selection : selected.entrySet()) {
            var allocation = new OrderAllocation(); allocation.setOrder(order); allocation.setWarehouseId(selection.getKey()); allocation.setAllocationAttempt(1); allocation.setQuantity(selection.getValue());
            allocation.setReserveOperationId(id(order.getId(), "reserve:" + selection.getKey())); allocation.setCommitOperationId(id(order.getId(), "commit:" + selection.getKey())); allocation.setState(ReservationState.INTENT); allocations.save(allocation);
            workflow.prepare(order.getId(), "normal:reserve:" + selection.getKey(), allocation.getReserveOperationId(), OperationType.WAREHOUSE_RESERVE, SagaStep.RESERVING,
                    selection.getKey(), null, new ReservationCommand(allocation.getReserveOperationId(), order.getId(), order.getProduct().getId(), allocation.getQuantity(), 1));
        }
        saga.setLastErrorCode(null);
    }
    @Transactional
    public boolean progress(Claim claim) {
        var order = orders.findByIdForUpdate(claim.orderId()).orElseThrow(); var saga = locked(claim);
        if (order.isCancelRequested() || !normal(saga.getStep())) return false;
        var parts = allocations.findByOrderIdOrderByWarehouseIdAsc(order.getId());
        switch (saga.getStep()) {
            case RESERVING -> reserved(order, saga, parts);
            case PAYING, PAYMENT_UNKNOWN -> paid(order, saga);
            case READY_TO_DISPATCH -> dispatch(order, saga, parts);
            case DISPATCHING, DISPATCH_UNKNOWN -> dispatched(order, saga, parts);
            case FINALISING -> finalised(order, saga, parts);
            case TRACKING -> applyEvents(order, saga);
            default -> { }
        }
        return saga.getStep() == SagaStep.TRACKING;
    }
    private void reserved(StoreOrder order, OrderSaga saga, List<OrderAllocation> parts) {
        if (parts.isEmpty()) return;
        for (var part : parts) {
            var operation = operation(part.getReserveOperationId());
            if (stopped(order, saga, operation, "RESERVATION_REJECTED")) return;
            if (operation.getState() == OperationState.SUCCEEDED) {
                var result = codec.read(operation.getResponseJson(), ReservationResult.class);
                if (!part.getReserveOperationId().equals(result.getOperationId()) || result.getState() != ReservationState.RESERVED || result.getQuantity() != part.getQuantity()) { review(saga, "RESERVATION_EVIDENCE_CONFLICT"); return; }
                part.setState(ReservationState.RESERVED); part.setReservationRef(result.getReservationRef());
            }
        }
        if (!completeQuantity(order, parts) || parts.stream().anyMatch(p -> p.getState() != ReservationState.RESERVED)) return;
        var payment = new PaymentRecord(); payment.setOrder(order); payment.setOperationId(id(order.getId(), "payment"));
        payment.setFromAccount(order.getCustomer().getBankAccountRef()); payment.setStoreAccount(properties.getStoreBankAccount()); payment.setAmount(order.getTotalAmount()); payment.setCurrency(order.getCurrency()); payment.setStatus(OperationStatus.PENDING); payments.save(payment);
        step(saga, SagaStep.PAYING);
        workflow.prepare(order.getId(), "normal:payment", payment.getOperationId(), OperationType.BANK_TRANSFER, SagaStep.PAYING, null, null,
                new TransferCommand(payment.getOperationId(), order.getId(), payment.getFromAccount(), payment.getStoreAccount(), new Money(payment.getAmount(), payment.getCurrency())));
    }
    private void paid(StoreOrder order, OrderSaga saga) {
        var payment = payments.findByOrderId(order.getId()).orElseThrow(); var operation = operation(payment.getOperationId());
        payment.setStatus(operation.getState() == OperationState.SUCCEEDED ? OperationStatus.UNKNOWN : status(operation.getState()));
        if (stopped(order, saga, operation, "PAYMENT_DECLINED")) return;
        if (operation.getState() == OperationState.SUCCEEDED) {
            var result = codec.read(operation.getResponseJson(), TransferResult.class);
            if (!payment.getOperationId().equals(result.getOperationId()) || result.getMoney().getAmount().compareTo(payment.getAmount()) != 0 || !payment.getCurrency().equals(result.getMoney().getCurrency())) { review(saga, "PAYMENT_EVIDENCE_CONFLICT"); return; }
            payment.setStatus(OperationStatus.SUCCEEDED); payment.setTransactionRef(result.getTransactionRef()); step(saga, SagaStep.READY_TO_DISPATCH);
        } else if (operation.getState() == OperationState.UNKNOWN) step(saga, SagaStep.PAYMENT_UNKNOWN);
    }
    private void dispatch(StoreOrder order, OrderSaga saga, List<OrderAllocation> parts) {
        var payment = payments.findByOrderId(order.getId()).orElseThrow();
        if (payment.getStatus() != OperationStatus.SUCCEEDED || payment.getTransactionRef() == null || !completeQuantity(order, parts) || parts.stream().anyMatch(p -> p.getState() != ReservationState.RESERVED)) { review(saga, "DISPATCH_PREREQUISITES_MISSING"); return; }
        var address = addresses.findByOrderId(order.getId()).orElseThrow();
        var delivery = new DeliveryRecord(); delivery.setOrder(order); delivery.setRequestId(id(order.getId(), "delivery")); delivery.setReadyOperationId(id(order.getId(), "ready")); delivery.setStage(DeliveryStage.NOT_REQUESTED); deliveries.save(delivery);
        var pickups = parts.stream().map(p -> new PickupAllocation(p.getWarehouseId(), order.getProduct().getId(), p.getQuantity(), p.getReservationRef())).toList();
        step(saga, SagaStep.DISPATCHING);
        workflow.prepare(order.getId(), "normal:delivery", delivery.getRequestId(), OperationType.DELIVERY_REQUEST, SagaStep.DISPATCHING, null, null,
                new DeliveryRequest(delivery.getRequestId(), order.getId(), order.getProduct().getId(), order.getQuantity(), pickups,
                        new DeliveryAddress(address.getAddressLine(), address.getCity(), address.getPostalCode(), address.getCountryCode()), order.getRecipientEmail()));
    }
    private void dispatched(StoreOrder order, OrderSaga saga, List<OrderAllocation> parts) {
        var delivery = deliveries.findByOrderId(order.getId()).orElseThrow(); var operation = operation(delivery.getRequestId());
        if (stopped(order, saga, operation, "DELIVERY_REJECTED")) return;
        if (operation.getState() == OperationState.UNKNOWN) { step(saga, SagaStep.DISPATCH_UNKNOWN); return; }
        if (operation.getState() != OperationState.SUCCEEDED) return;
        var receipt = codec.read(operation.getResponseJson(), DeliveryReceipt.class);
        if (receipt.getStage() == DeliveryStage.LOST) { delivery.setStage(DeliveryStage.LOST); fail(order, saga, "DELIVERY_LOST"); return; }
        if (!receipt.isPickupArranged() || receipt.getStage() != DeliveryStage.REQUEST_RECEIVED) { review(saga, "PICKUP_ARRANGEMENT_EVIDENCE_REQUIRED"); return; }
        delivery.setDeliveryRef(receipt.getDeliveryRef()); delivery.setPickupArranged(true); delivery.setPickupScheduledAt(receipt.getPickupScheduledAt()); delivery.setStage(DeliveryStage.REQUEST_RECEIVED);
        step(saga, SagaStep.FINALISING);
        for (var part : parts) workflow.prepare(order.getId(), "normal:commit:" + part.getWarehouseId(), part.getCommitOperationId(), OperationType.WAREHOUSE_COMMIT,
                SagaStep.FINALISING, part.getWarehouseId(), null, new InventoryOperationCommand(part.getCommitOperationId(), order.getId(), part.getReserveOperationId(), part.getReservationRef(), "NORMAL_ORDER_FINALISATION", false));
    }
    private void finalised(StoreOrder order, OrderSaga saga, List<OrderAllocation> parts) {
        var delivery = deliveries.findByOrderId(order.getId()).orElseThrow();
        for (var part : parts) {
            var operation = operation(part.getCommitOperationId()); if (stopped(order, saga, operation, "INVENTORY_COMMIT_REJECTED")) return;
            if (operation.getState() == OperationState.SUCCEEDED) {
                var result = codec.read(operation.getResponseJson(), ReservationResult.class);
                if (result.getState() != ReservationState.COMMITTED || result.getQuantity() != part.getQuantity() || !part.getReservationRef().equals(result.getReservationRef())
                        || !(part.getCommitOperationId().equals(result.getOperationId()) || part.getReserveOperationId().equals(result.getOperationId()))) { review(saga, "INVENTORY_COMMIT_EVIDENCE_CONFLICT"); return; }
                part.setState(ReservationState.COMMITTED);
            }
        }
        if (!completeQuantity(order, parts) || parts.stream().anyMatch(p -> p.getState() != ReservationState.COMMITTED)) return;
        var ready = operations.findByOperationId(delivery.getReadyOperationId());
        if (ready.isEmpty()) {
            workflow.prepare(order.getId(), "normal:ready", delivery.getReadyOperationId(), OperationType.DELIVERY_READY, SagaStep.FINALISING, null, delivery.getRequestId(),
                    new DeliveryControlCommand(delivery.getReadyOperationId(), order.getId(), "ALL_INVENTORY_CONFIRMED", parts.stream().map(OrderAllocation::getReservationRef).toList())); return;
        }
        if (stopped(order, saga, ready.get(), "INVENTORY_READY_REJECTED")) return;
        if (ready.get().getState() == OperationState.SUCCEEDED) {
            var receipt = codec.read(ready.get().getResponseJson(), DeliveryReceipt.class);
            if (!delivery.getRequestId().equals(receipt.getRequestId()) || !delivery.getDeliveryRef().equals(receipt.getDeliveryRef()) || !receipt.isPickupArranged()) { review(saga, "INVENTORY_READY_EVIDENCE_CONFLICT"); return; }
            if (receipt.getStage() == DeliveryStage.LOST) { delivery.setStage(DeliveryStage.LOST); fail(order, saga, "DELIVERY_LOST"); return; }
            delivery.setInventoryReady(true); setStatus(order, OrderStatus.ACTIVE, "INVENTORY_AND_PICKUP_CONFIRMED"); step(saga, SagaStep.TRACKING); applyEvents(order, saga);
        }
    }
    private void applyEvents(StoreOrder order, OrderSaga saga) {
        var delivery = deliveries.findByOrderId(order.getId()).orElseThrow();
        if (!delivery.isInventoryReady()) return;
        for (var row : events.findByOrderIdOrderBySequenceAsc(order.getId())) {
            if (row.isApplied()) continue;
            var event = codec.read(row.getPayloadJson(), DeliveryStageChanged.class);
            if (!event.getRequestId().equals(delivery.getRequestId()) || !event.getDeliveryRef().equals(delivery.getDeliveryRef())) { review(saga, "DELIVERY_EVENT_REFERENCE_CONFLICT"); return; }
            if (event.getSequence() != delivery.getLastSequence() + 1) { saga.setLastErrorCode("DELIVERY_EVENT_GAP"); return; }
            DeliveryStage expected = switch ((int) delivery.getLastSequence()) { case 0 -> DeliveryStage.REQUEST_RECEIVED; case 1 -> DeliveryStage.PICKED_UP; case 2 -> DeliveryStage.IN_TRANSIT; case 3 -> DeliveryStage.DELIVERED; default -> null; };
            if (event.getStage() != expected && !(event.getStage() == DeliveryStage.LOST && delivery.getLastSequence() > 0 && delivery.getLastSequence() < 4)) { review(saga, "DELIVERY_STAGE_CONFLICT"); return; }
            row.setApplied(true); delivery.setLastSequence(event.getSequence()); delivery.setStage(event.getStage()); saga.setLastErrorCode(null);
            history.save(new OrderHistory(order, order.getStatus(), order.getStatus(), "DELIVERY_" + event.getStage(), order.getId().toString()));
            switch (event.getStage()) {
                case PICKED_UP -> notifications.stage(order.getId(), delivery.getDeliveryRef(), NotificationType.PICKED_UP);
                case IN_TRANSIT -> notifications.stage(order.getId(), delivery.getDeliveryRef(), NotificationType.IN_TRANSIT);
                case DELIVERED -> { notifications.stage(order.getId(), delivery.getDeliveryRef(), NotificationType.DELIVERED); setStatus(order, OrderStatus.COMPLETED, "DELIVERY_COMPLETED"); step(saga, SagaStep.DONE); }
                case LOST -> { fail(order, saga, "DELIVERY_LOST"); return; }
                default -> { }
            }
        }
    }
    @Transactional
    public void release(Claim claim, String errorCode) {
        var saga = sagas.findByOrderIdForUpdate(claim.orderId()).orElseThrow();
        if (!Objects.equals(saga.getLeaseOwner(), claim.token())) return;
        saga.setLeaseOwner(null); saga.setLeaseUntil(null); saga.setNextAttemptAt(Instant.now().plusSeconds(saga.getStep() == SagaStep.TRACKING ? 2 : 1));
        if (errorCode != null && normal(saga.getStep())) saga.setLastErrorCode(errorCode);
    }
    private OrderSaga locked(Claim claim) {
        var saga = sagas.findByOrderIdForUpdate(claim.orderId()).orElseThrow();
        if (!Objects.equals(saga.getLeaseOwner(), claim.token()) || saga.getLeaseUntil().isBefore(Instant.now())) throw new IllegalStateException("Normal order lease changed.");
        return saga;
    }
    private boolean stopped(StoreOrder order, OrderSaga saga, ExternalOperation operation, String rejection) {
        if (operation.getState() == OperationState.DECLINED || operation.getState() == OperationState.CANCELLED) { fail(order, saga, rejection); return true; }
        if (operation.getState() == OperationState.MANUAL_REVIEW) { review(saga, "OPERATION_REQUIRES_REVIEW"); return true; } return false;
    }
    private boolean completeQuantity(StoreOrder order, List<OrderAllocation> parts) { return !parts.isEmpty() && parts.stream().mapToLong(OrderAllocation::getQuantity).sum() == order.getQuantity(); }
    private ExternalOperation operation(UUID id) { return operations.findByOperationId(id).orElseThrow(); }
    private void fail(StoreOrder order, OrderSaga saga, String reason) { setStatus(order, OrderStatus.CANCELLING, reason); step(saga, SagaStep.COMPENSATING); saga.setLastErrorCode(reason); }
    private void review(OrderSaga saga, String reason) { step(saga, SagaStep.MANUAL_REVIEW); saga.setLastErrorCode(reason); }
    private void step(OrderSaga saga, SagaStep next) {
        if (saga.getStep() != next) { saga.setStep(next); saga.setAttempts(0); history.save(new OrderHistory(saga.getOrder(), saga.getOrder().getStatus(), saga.getOrder().getStatus(), "STEP_" + next, saga.getOrder().getId().toString())); }
    }
    private void setStatus(StoreOrder order, OrderStatus next, String reason) {
        if (order.getStatus() != next) { history.save(new OrderHistory(order, order.getStatus(), next, reason, order.getId().toString())); order.setStatus(next); }
    }
    private OperationStatus status(OperationState state) { return switch (state) { case SUCCEEDED -> OperationStatus.SUCCEEDED; case DECLINED -> OperationStatus.DECLINED; case CANCELLED -> OperationStatus.CANCELLED; case UNKNOWN, MANUAL_REVIEW -> OperationStatus.UNKNOWN; default -> OperationStatus.PENDING; }; }
    public static UUID id(UUID orderId, String key) { return UUID.nameUUIDFromBytes((orderId + ":" + key).getBytes(StandardCharsets.UTF_8)); }
    private boolean normal(SagaStep step) { return !List.of(SagaStep.DONE, SagaStep.COMPENSATING, SagaStep.MANUAL_REVIEW).contains(step); }
    public record Claim(UUID orderId, String token, SagaStep step, UUID productId, boolean needsStock, List<UUID> warehouses, UUID requestId, long afterSequence) { }
    public record StockResult(UUID warehouseId, StockSnapshot snapshot, String errorCode) { }
}
