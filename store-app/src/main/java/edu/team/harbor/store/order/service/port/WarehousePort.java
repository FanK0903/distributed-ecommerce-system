package edu.team.harbor.store.order.service.port;

import edu.team.harbor.contracts.*;
import java.util.UUID;
import java.util.List;

/** Capability boundary only; provider implementations belong to later milestones. */
public interface WarehousePort {
    StockSnapshot queryStock(UUID warehouseId, UUID productId);
    ReservationResult reserveStock(UUID warehouseId, ReservationCommand command);
    ReservationResult queryReservation(UUID warehouseId, UUID operationId);
    ReservationResult commitReservation(UUID warehouseId, InventoryOperationCommand command);
    ReservationResult releaseReservation(UUID warehouseId, InventoryOperationCommand command);
    ReservationResult restoreStock(UUID warehouseId, InventoryOperationCommand command);
}
