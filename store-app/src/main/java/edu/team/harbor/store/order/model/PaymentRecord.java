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
@Table(name = "payment_record", uniqueConstraints = {@UniqueConstraint(columnNames = {"order_id"}), @UniqueConstraint(columnNames = {"operation_id"})})
public class PaymentRecord extends AuditedEntity {
    @NotNull @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @NotNull @Column(name = "operation_id", updatable = false, nullable = false)
    private UUID operationId;

    @NotNull @Column(name = "from_account", updatable = false, nullable = false, length = 255)
    private String fromAccount;

    @NotNull @Column(name = "store_account", updatable = false, nullable = false, length = 255)
    private String storeAccount;

    @NotNull @Column(name = "amount", updatable = false, nullable = false, precision = 20, scale = 2)
    private BigDecimal amount;

    @NotNull @Column(name = "currency", updatable = false, nullable = false, length = 3)
    private String currency;

    @NotNull @Enumerated(EnumType.STRING) @Column(name = "status", nullable = false, length = 30)
    private OperationStatus status;

    @Column(name = "transaction_ref", length = 255)
    private String transactionRef;
}
