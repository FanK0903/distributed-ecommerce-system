package edu.team.harbor.store.order.integration;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.order.service.port.WarehousePort;
import org.springframework.stereotype.Component;
import java.util.UUID;

@Component
public class WarehouseClient implements WarehousePort {
    private final RemoteHttpClient http;
    private final WarehouseAddressService addresses;
    public WarehouseClient(RemoteHttpClient http, WarehouseAddressService addresses) { this.http = http; this.addresses = addresses; }
    public StockSnapshot queryStock(UUID warehouse, UUID product) {
        return http.queryStock(addresses.resolve(warehouse), "/internal/v1/stock/" + product, StockSnapshot.class,
                result -> http.require(warehouse.equals(result.getWarehouseId()) && product.equals(result.getProductId())));
    }
    public ReservationResult reserveStock(UUID warehouse, ReservationCommand command) {
        return http.call(addresses.resolve(warehouse), "/internal/v1/reservations/" + command.getOperationId(), command, ReservationResult.class, result -> {
            http.require(command.getOperationId().equals(result.getOperationId()));
            if (result.getStatus() == OperationStatus.SUCCEEDED) http.require(result.getQuantity() == command.getQuantity() && result.getState() == ReservationState.RESERVED);
        });
    }
    public ReservationResult queryReservation(UUID warehouse, UUID id) {
        return http.call(addresses.resolve(warehouse), "/internal/v1/reservations/" + id, null, ReservationResult.class, result -> http.require(id.equals(result.getOperationId())));
    }
    public ReservationResult commitReservation(UUID warehouse, InventoryOperationCommand command) { return mutate(warehouse, command, "commit", ReservationState.COMMITTED); }
    public ReservationResult releaseReservation(UUID warehouse, InventoryOperationCommand command) { return mutate(warehouse, command, "release", ReservationState.RELEASED); }
    public ReservationResult restoreStock(UUID warehouse, InventoryOperationCommand command) { return mutate(warehouse, command, "restore", ReservationState.RESTORED); }
    private ReservationResult mutate(UUID warehouse, InventoryOperationCommand command, String action, ReservationState expected) {
        return http.call(addresses.resolve(warehouse), "/internal/v1/reservations/" + command.getReserveOperationId() + "/" + action,
                command, ReservationResult.class, result -> {
                    http.require(command.getOperationId().equals(result.getOperationId()));
                    if (result.getStatus() == OperationStatus.SUCCEEDED) http.require(result.getState() == expected);
                });
    }
}
