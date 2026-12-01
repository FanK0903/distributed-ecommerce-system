package edu.team.harbor.bank.model;

import edu.team.harbor.contracts.OperationStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Check;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

// Like tutorial 3, one record describes money moving from one account to another.
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "bank_transaction", uniqueConstraints =
        @UniqueConstraint(columnNames = {"type", "operation_id"}))
@Check(constraints = "amount > 0 AND (status <> 'SUCCEEDED' OR "
        + "(transaction_ref IS NOT NULL AND from_account IS NOT NULL "
        + "AND to_account IS NOT NULL AND from_account <> to_account))")
public class TransactionRecord {

    public enum Type { PAYMENT, REFUND }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Type type;

    @Column(nullable = false)
    private UUID operationId;

    @Column(nullable = false)
    private UUID orderRef;

    private String fromAccount;
    private String toAccount;

    @Column(nullable = false, precision = 20, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    // Refunds refer to the successful payment; rejected requests may refer to nothing.
    private String originalTransactionRef;
    private String requestReason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private OperationStatus status = OperationStatus.PENDING;

    @Column(unique = true)
    private String transactionRef;

    private String reasonCode;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant completedAt;

    public TransactionRecord(Type type, UUID operationId, UUID orderRef,
                             BigDecimal amount, String currency) {
        this.type = type;
        this.operationId = operationId;
        this.orderRef = orderRef;
        this.amount = amount;
        this.currency = currency;
    }

    @PrePersist
    protected void recordCreation() {
        createdAt = Instant.now();
    }
}
