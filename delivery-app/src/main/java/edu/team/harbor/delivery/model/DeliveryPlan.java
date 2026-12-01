package edu.team.harbor.delivery.model;

import edu.team.harbor.contracts.DeliveryStage;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "delivery_plan", uniqueConstraints = @UniqueConstraint(columnNames = "order_id"))
@Getter @Setter @NoArgsConstructor
public class DeliveryPlan {
    @Id private UUID requestId;
    @Column(name = "order_id", nullable = false) private UUID orderId;
    @Version private Long version;
    @Column(length = 64) private String fingerprint;
    @Column(columnDefinition = "text") private String requestJson;
    @Column(columnDefinition = "text") private String acceptanceJson;
    private boolean accepted;
    private boolean fenced;
    private boolean stopped;
    private boolean pickedUp;
    private boolean inventoryReady;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32)
    private DeliveryStage stage = DeliveryStage.NOT_REQUESTED;
    private long sequence;
    private Instant pickupScheduledAt;
    private Instant nextStageAt;
    private long stageDelayMs;
    private long policyRevision;
    @Column(columnDefinition = "text") private String policyJson;
    private int lossAtSequence;
    @Column(nullable = false) private Instant createdAt = Instant.now();

    public DeliveryPlan(UUID requestId, UUID orderId) {
        this.requestId = requestId;
        this.orderId = orderId;
    }
}
