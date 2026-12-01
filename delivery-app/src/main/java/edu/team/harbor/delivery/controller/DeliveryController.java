package edu.team.harbor.delivery.controller;

import edu.team.harbor.contracts.*;
import edu.team.harbor.delivery.service.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.*;

// Adapted from tutorial-8 EmployeeController's constructor-injected service and resource mappings.
@RestController
@RequestMapping("/internal/v1/deliveries")
public class DeliveryController {
    private final DeliveryService service;
    private final DeliveryTransactions queries;

    public DeliveryController(DeliveryService service, DeliveryTransactions queries) {
        this.service = service;
        this.queries = queries;
    }

    @PutMapping("/{id}")
    public DeliveryReceipt accept(@PathVariable UUID id, @RequestBody @Valid DeliveryRequest request) {
        return service.accept(id, request);
    }

    @GetMapping("/{id}")
    public DeliveryReceipt query(@PathVariable UUID id) { return queries.query(id); }

    @GetMapping("/{id}/events")
    public List<DeliveryStageChanged> events(@PathVariable UUID id, @RequestParam(defaultValue = "0") long afterSequence) {
        return queries.history(id, afterSequence);
    }

    @GetMapping("/{id}/controls/{operationId}")
    public DeliveryReceipt queryControl(@PathVariable UUID id, @PathVariable UUID operationId) {
        return queries.queryControl(id, operationId);
    }

    @PutMapping("/{id}/inventory-ready")
    public DeliveryReceipt ready(@PathVariable UUID id, @RequestBody @Valid DeliveryControlCommand command) {
        return service.control(id, "INVENTORY_READY", command);
    }

    @PutMapping("/{id}/abort-if-unaccepted")
    public DeliveryReceipt abort(@PathVariable UUID id, @RequestBody @Valid DeliveryControlCommand command) {
        return service.control(id, "ABORT_IF_UNACCEPTED", command);
    }

    @PutMapping("/{id}/system-stop")
    public DeliveryReceipt stop(@PathVariable UUID id, @RequestBody @Valid DeliveryControlCommand command) {
        return service.control(id, "SYSTEM_STOP", command);
    }
}
