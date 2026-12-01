package edu.team.harbor.delivery.controller;

import edu.team.harbor.delivery.dto.ReplayCommand;
import edu.team.harbor.delivery.service.PublicationMaintenance;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/publications")
public class PublicationController {
    private final PublicationMaintenance maintenance;
    public PublicationController(PublicationMaintenance maintenance) { this.maintenance = maintenance; }

    @GetMapping("/{eventId}")
    public PublicationMaintenance.PublicationView query(@PathVariable UUID eventId) { return maintenance.query(eventId); }

    @PutMapping("/{eventId}/replay")
    public ResponseEntity<Void> replay(@PathVariable UUID eventId, @RequestBody @Valid ReplayCommand command) {
        maintenance.replay(eventId, command);
        return ResponseEntity.noContent().build();
    }
}
