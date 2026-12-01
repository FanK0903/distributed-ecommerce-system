package edu.team.harbor.warehouse.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.warehouse.config.WarehouseIdentity;
import edu.team.harbor.warehouse.errors.WarehouseException;
import edu.team.harbor.warehouse.model.*;
import edu.team.harbor.warehouse.repository.*;
import org.springframework.http.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
public class InventoryService {
    private static final Logger log = LoggerFactory.getLogger(InventoryService.class);
    private final WarehouseIdentity identity;
    private final StockItemRepository stockItems;
    private final StockReservationRepository reservations;
    private final StockMovementRepository movements;
    private final RequestFingerprint fingerprints;

    public InventoryService(WarehouseIdentity identity, StockItemRepository stockItems,
            StockReservationRepository reservations, StockMovementRepository movements,
            RequestFingerprint fingerprints) {
        this.identity = identity;
        this.stockItems = stockItems;
        this.reservations = reservations;
        this.movements = movements;
        this.fingerprints = fingerprints;
    }

    @Transactional(readOnly = true)
    public StockSnapshot stock(UUID productId) {
        StockItem item = stockItems.findByWarehouseIdAndProductId(identity.warehouseId(), productId)
                .orElseThrow(() -> notFound("PRODUCT_NOT_STOCKED", "Product is not stocked by this warehouse."));
        return new StockSnapshot(identity.warehouseId(), productId, item.getOnHand(), item.getReserved(),
                item.available(), item.getVersion());
    }

    @Transactional
    public ReservationResult reserve(UUID operationId, ReservationCommand command) {
        if (!operationId.equals(command.getOperationId())) {
            throw conflict("OPERATION_ID_MISMATCH", "Path and body operation IDs must match.");
        }
        String fingerprint = fingerprints.reservation(command);
        var existing = reservations.findByReserveOperationId(operationId);
        if (existing.isPresent()) return sameReservation(existing.get(), fingerprint);

        StockItem item = stockItems.findForUpdate(identity.warehouseId(), command.getProductId())
                .orElseThrow(() -> notFound("PRODUCT_NOT_STOCKED", "Product is not stocked by this warehouse."));
        existing = reservations.findByReserveOperationId(operationId);
        if (existing.isPresent()) return sameReservation(existing.get(), fingerprint);

        if (item.available() < command.getQuantity()) {
            StockReservation declined = new StockReservation(operationId, command.getOrderId(),
                    command.getProductId(), command.getQuantity(), command.getAllocationAttempt(), fingerprint,
                    OperationStatus.DECLINED, ReservationState.UNKNOWN, null, "NO_STOCK");
            reservations.save(declined);
            log.info("inventory_reserve warehouseId={} operationId={} orderId={} productId={} quantity={} result=DECLINED reason=NO_STOCK",
                    identity.warehouseId(), operationId, command.getOrderId(), command.getProductId(), command.getQuantity());
            return result(declined, operationId);
        }

        String reservationRef = UUID.randomUUID().toString();
        StockReservation reservation = new StockReservation(operationId, command.getOrderId(),
                command.getProductId(), command.getQuantity(), command.getAllocationAttempt(), fingerprint,
                OperationStatus.SUCCEEDED, ReservationState.RESERVED, reservationRef, null);
        item.reserve(command.getQuantity());
        reservations.save(reservation);
        stockItems.save(item);
        movements.save(new StockMovement(operationId, reservation.getId(), MovementType.RESERVE,
                0, command.getQuantity(), fingerprint, ReservationState.RESERVED, OperationStatus.SUCCEEDED,
                "RESERVE", false));
        log.info("inventory_reserve warehouseId={} operationId={} orderId={} productId={} quantity={} result=SUCCEEDED state=RESERVED",
                identity.warehouseId(), operationId, command.getOrderId(), command.getProductId(), command.getQuantity());
        return result(reservation, operationId);
    }

    @Transactional(readOnly = true)
    public ReservationResult reservation(UUID operationId) {
        return reservations.findByReserveOperationId(operationId)
                .map(value -> result(value, operationId))
                .orElseThrow(() -> notFound("RESERVATION_NOT_FOUND", "Reservation was not found."));
    }

    @Transactional
    public ReservationResult commit(UUID reserveOperationId, InventoryOperationCommand command) {
        return mutate(reserveOperationId, command, MovementType.COMMIT,
                ReservationState.RESERVED, ReservationState.COMMITTED);
    }

    @Transactional
    public ReservationResult release(UUID reserveOperationId, InventoryOperationCommand command) {
        return mutate(reserveOperationId, command, MovementType.RELEASE,
                ReservationState.RESERVED, ReservationState.RELEASED);
    }

    @Transactional
    public ReservationResult restore(UUID reserveOperationId, InventoryOperationCommand command) {
        return mutate(reserveOperationId, command, MovementType.RESTORE,
                ReservationState.COMMITTED, ReservationState.RESTORED);
    }

    private ReservationResult mutate(UUID reserveOperationId, InventoryOperationCommand command,
            MovementType type, ReservationState required, ReservationState target) {
        if (!reserveOperationId.equals(command.getReserveOperationId())) {
            throw conflict("RESERVATION_ID_MISMATCH", "Path and body reservation IDs must match.");
        }
        String fingerprint = fingerprints.mutation(command, type.name());
        var previous = movements.findByOperationId(command.getOperationId());
        if (previous.isPresent()) return sameMutation(previous.get(), fingerprint);

        StockReservation reservation = reservations.findByOperationIdForUpdate(reserveOperationId)
                .orElseThrow(() -> notFound("RESERVATION_NOT_FOUND", "Reservation was not found."));
        if (!reservation.getOrderId().equals(command.getOrderId())
                || command.getReservationRef() != null
                && !command.getReservationRef().equals(reservation.getReservationRef())) {
            throw conflict("RESERVATION_MISMATCH", "Command does not match the reservation.");
        }
        previous = movements.findByOperationId(command.getOperationId());
        if (previous.isPresent()) return sameMutation(previous.get(), fingerprint);
        if (reservation.getOutcomeStatus() != OperationStatus.SUCCEEDED || reservation.getState() != required) {
            movements.save(new StockMovement(command.getOperationId(), reservation.getId(), type,
                    0, 0, fingerprint, reservation.getState(), OperationStatus.DECLINED,
                    "INVALID_RESERVATION_STATE", command.isSimulatedRestoration()));
            log.info("inventory_mutation warehouseId={} operationId={} reserveOperationId={} orderId={} type={} result=DECLINED state={} reason=INVALID_RESERVATION_STATE",
                    identity.warehouseId(), command.getOperationId(), reserveOperationId,
                    command.getOrderId(), type, reservation.getState());
            return new ReservationResult(command.getOperationId(), OperationStatus.DECLINED,
                    reservation.getState(), null, null, "INVALID_RESERVATION_STATE");
        }

        StockItem item = stockItems.findForUpdate(identity.warehouseId(), reservation.getProductId())
                .orElseThrow(() -> notFound("PRODUCT_NOT_STOCKED", "Product is not stocked by this warehouse."));
        int quantity = reservation.getQuantity();
        int onHandDelta = 0;
        int reservedDelta = 0;
        switch (type) {
            case COMMIT -> { item.commit(quantity); onHandDelta = -quantity; reservedDelta = -quantity; }
            case RELEASE -> { item.release(quantity); reservedDelta = -quantity; }
            case RESTORE -> { item.restore(quantity); onHandDelta = quantity; }
            default -> throw new IllegalArgumentException("Unsupported inventory mutation.");
        }
        reservation.moveTo(target);
        stockItems.save(item);
        reservations.save(reservation);
        movements.save(new StockMovement(command.getOperationId(), reservation.getId(), type,
                onHandDelta, reservedDelta, fingerprint, target, OperationStatus.SUCCEEDED,
                command.getReasonCode(),
                command.isSimulatedRestoration()));
        log.info("inventory_mutation warehouseId={} operationId={} reserveOperationId={} orderId={} productId={} quantity={} type={} result=SUCCEEDED state={}",
                identity.warehouseId(), command.getOperationId(), reserveOperationId, command.getOrderId(),
                reservation.getProductId(), quantity, type, target);
        return new ReservationResult(command.getOperationId(), OperationStatus.SUCCEEDED, target,
                reservation.getReservationRef(), quantity, null);
    }

    private ReservationResult sameReservation(StockReservation reservation, String fingerprint) {
        if (!reservation.getRequestFingerprint().equals(fingerprint)) {
            log.warn("inventory_idempotency_conflict warehouseId={} operationId={} type=RESERVE",
                    identity.warehouseId(), reservation.getReserveOperationId());
            throw conflict("IDEMPOTENCY_CONFLICT", "Operation ID was already used for another reservation.");
        }
        log.info("inventory_idempotent_replay warehouseId={} operationId={} type=RESERVE result={} state={}",
                identity.warehouseId(), reservation.getReserveOperationId(),
                reservation.getOutcomeStatus(), reservation.getState());
        return result(reservation, reservation.getReserveOperationId());
    }

    private ReservationResult sameMutation(StockMovement movement, String fingerprint) {
        if (!movement.getRequestFingerprint().equals(fingerprint)) {
            log.warn("inventory_idempotency_conflict warehouseId={} operationId={} type={}",
                    identity.warehouseId(), movement.getOperationId(), movement.getType());
            throw conflict("IDEMPOTENCY_CONFLICT", "Operation ID was already used for another inventory change.");
        }
        StockReservation reservation = reservations.findById(movement.getReservationId())
                .orElseThrow(() -> new IllegalStateException("Movement reservation is missing."));
        boolean succeeded = movement.getOutcomeStatus() == OperationStatus.SUCCEEDED;
        log.info("inventory_idempotent_replay warehouseId={} operationId={} type={} result={} state={}",
                identity.warehouseId(), movement.getOperationId(), movement.getType(),
                movement.getOutcomeStatus(), movement.getResultState());
        return new ReservationResult(movement.getOperationId(), movement.getOutcomeStatus(),
                movement.getResultState(), succeeded ? reservation.getReservationRef() : null,
                succeeded ? reservation.getQuantity() : null,
                succeeded ? null : movement.getReasonCode());
    }

    private ReservationResult result(StockReservation reservation, UUID responseOperationId) {
        Integer quantity = reservation.getOutcomeStatus() == OperationStatus.SUCCEEDED
                ? reservation.getQuantity() : null;
        return new ReservationResult(responseOperationId, reservation.getOutcomeStatus(), reservation.getState(),
                reservation.getReservationRef(), quantity, reservation.getReasonCode());
    }

    private WarehouseException notFound(String code, String message) {
        return new WarehouseException(code, message, HttpStatus.NOT_FOUND);
    }

    private WarehouseException conflict(String code, String message) {
        return new WarehouseException(code, message, HttpStatus.CONFLICT);
    }
}
