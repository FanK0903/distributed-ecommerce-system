package edu.team.harbor.warehouse.controller;

import edu.team.harbor.contracts.*;
import edu.team.harbor.warehouse.service.InventoryService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@Validated
@RestController
@RequestMapping("/internal/v1")
public class WarehouseController {
    private final InventoryService inventory;

    public WarehouseController(InventoryService inventory) {
        this.inventory = inventory;
    }

    @GetMapping("/stock/{productId}")
    public StockSnapshot stock(@PathVariable UUID productId) {
        return inventory.stock(productId);
    }

    @PutMapping("/reservations/{operationId}")
    public ResponseEntity<ReservationResult> reserve(@PathVariable UUID operationId,
            @Valid @RequestBody ReservationCommand command) {
        ReservationResult result = inventory.reserve(operationId, command);
        return ResponseEntity.status(result.getStatus() == OperationStatus.DECLINED ? 409 : 200).body(result);
    }

    @GetMapping("/reservations/{operationId}")
    public ReservationResult reservation(@PathVariable UUID operationId) {
        return inventory.reservation(operationId);
    }

    @PutMapping("/reservations/{reserveOperationId}/commit")
    public ResponseEntity<ReservationResult> commit(@PathVariable UUID reserveOperationId,
            @Valid @RequestBody InventoryOperationCommand command) {
        return mutationResponse(inventory.commit(reserveOperationId, command));
    }

    @PutMapping("/reservations/{reserveOperationId}/release")
    public ResponseEntity<ReservationResult> release(@PathVariable UUID reserveOperationId,
            @Valid @RequestBody InventoryOperationCommand command) {
        return mutationResponse(inventory.release(reserveOperationId, command));
    }

    @PutMapping("/reservations/{reserveOperationId}/restore")
    public ResponseEntity<ReservationResult> restore(@PathVariable UUID reserveOperationId,
            @Valid @RequestBody InventoryOperationCommand command) {
        return mutationResponse(inventory.restore(reserveOperationId, command));
    }

    private ResponseEntity<ReservationResult> mutationResponse(ReservationResult result) {
        return ResponseEntity.status(result.getStatus() == OperationStatus.DECLINED ? 409 : 200).body(result);
    }
}
