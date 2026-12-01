package edu.team.harbor.store.order.model;

import edu.team.harbor.store.model.AuditedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "cancellation_record", indexes = @Index(name="idx_cancellation_due", columnList="complete,next_attempt_at"))
public class CancellationRecord extends AuditedEntity {
    @OneToOne(fetch=FetchType.LAZY, optional=false) @JoinColumn(nullable=false, unique=true, updatable=false)
    private StoreOrder order;
    @Column(nullable=false, updatable=false, length=20) private String source;
    @Column(nullable=false, updatable=false, length=100) private String reason;
    @Enumerated(EnumType.STRING) @Column(nullable=false, length=30) private CancellationState state;
    @Enumerated(EnumType.STRING) @Column(nullable=false, updatable=false, length=30) private OrderStatus previousStatus;
    @Enumerated(EnumType.STRING) @Column(nullable=false, updatable=false, length=30) private SagaStep previousStep;
    @Column(nullable=false) private boolean deliverySafe;
    @Column(nullable=false) private boolean pickedUp;
    @Column(nullable=false) private boolean complete;
    @Column(nullable=false) private int attempts;
    @Column(nullable=false) private Instant nextAttemptAt = Instant.now();
    @Column(length=100) private String attentionCode;
}
