package edu.team.harbor.delivery.controller;

import edu.team.harbor.delivery.dto.PolicyUpdate;
import edu.team.harbor.delivery.service.SimulationService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1/simulation")
public class SimulationController {
    private final SimulationService simulation;
    public SimulationController(SimulationService simulation) { this.simulation = simulation; }

    @GetMapping
    public SimulationService.PolicyView current() { return simulation.current(); }

    @PutMapping
    public SimulationService.PolicyView update(@RequestBody @Valid PolicyUpdate update) { return simulation.update(update); }
}
