package edu.team.harbor.store.order.model;

import edu.team.harbor.store.model.AuditedEntity;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import lombok.AccessLevel;
import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;


@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "order_saga", indexes = @Index(name = "idx_saga_due", columnList = "step,next_attempt_at"))
public class OrderSaga extends AuditedEntity {

    @NotNull
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, unique = true, updatable = false)
    private StoreOrder order;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private SagaStep step = SagaStep.RESERVING;

    @Min(0)
    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    @NotNull
    private Instant nextAttemptAt = Instant.now();

    @Column(length = 100)
    private String leaseOwner;

    private Instant leaseUntil;

    @Column(length = 100)
    private String lastErrorCode;



    public OrderSaga(StoreOrder order) {
        this.order = order;
    }

}
