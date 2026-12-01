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
@Table(name = "order_history", indexes = @Index(name = "idx_history_order_created", columnList = "order_id,created_at"))
public class OrderHistory extends AuditedEntity {

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @Enumerated(EnumType.STRING)
    @Column(length = 30, updatable = false)
    private OrderStatus oldStatus;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30, updatable = false)
    private OrderStatus newStatus;

    @NotBlank @Size(max = 100)
    @Column(nullable = false, length = 100, updatable = false)
    private String reasonCode;

    @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,64}")
    @Column(nullable = false, length = 64, updatable = false)
    private String correlationId;



    public OrderHistory(StoreOrder order, OrderStatus oldStatus, OrderStatus newStatus, String reasonCode, String correlationId) {
        this.order = order;
        this.oldStatus = oldStatus;
        this.newStatus = newStatus;
        this.reasonCode = reasonCode;
        this.correlationId = correlationId;
    }

}
