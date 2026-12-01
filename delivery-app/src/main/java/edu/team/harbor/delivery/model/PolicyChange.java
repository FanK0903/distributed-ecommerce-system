package edu.team.harbor.delivery.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

@Entity @Table(name = "delivery_policy_change")
@Getter @Setter @NoArgsConstructor
public class PolicyChange {
    @Id private UUID operationId;
    @Column(nullable = false, length = 64) private String fingerprint;
    @Column(nullable = false, length = 100) private String actor;
    @Column(nullable = false, length = 255) private String reason;
    @Column(nullable = false, columnDefinition = "text") private String beforeJson;
    @Column(nullable = false, columnDefinition = "text") private String afterJson;
    @Column(nullable = false) private Instant createdAt = Instant.now();
}
