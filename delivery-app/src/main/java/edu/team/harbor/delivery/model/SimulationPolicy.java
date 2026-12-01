package edu.team.harbor.delivery.model;

import jakarta.persistence.*;
import lombok.*;

@Entity @Table(name = "delivery_policy")
@Getter @Setter @NoArgsConstructor
public class SimulationPolicy {
    @Id private int id = 1;
    @Version private long revision;
    private long stageDelayMs = 5000;
    private double lossProbability = 0.05;
    @Column(nullable = false, columnDefinition = "text") private String overridesJson = "{}";
    @Column(length = 32) private String forcedLossAfter;
}
