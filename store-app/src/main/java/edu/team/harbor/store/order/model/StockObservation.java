package edu.team.harbor.store.order.model;

import edu.team.harbor.store.model.AuditedEntity;
import edu.team.harbor.contracts.*;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "stock_observation", uniqueConstraints = {@UniqueConstraint(columnNames = {"order_id", "warehouse_id"})})
public class StockObservation extends AuditedEntity {
    @NotNull @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @NotNull @Column(name = "warehouse_id", nullable = false)
    private UUID warehouseId;

    @Column(name = "available")
    private Integer available;

    @Column(name = "on_hand")
    private Integer onHand;

    @Column(name = "reserved")
    private Integer reserved;

    @NotNull @Column(name = "observed_at", nullable = false)
    private Instant observedAt;

    @Column(name = "error_code", length = 100)
    private String errorCode;
}
