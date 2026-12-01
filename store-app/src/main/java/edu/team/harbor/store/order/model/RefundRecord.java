package edu.team.harbor.store.order.model;

import edu.team.harbor.store.model.AuditedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.util.UUID;
import java.math.BigDecimal;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name="refund_record")
public class RefundRecord extends AuditedEntity {
    @OneToOne(fetch=FetchType.LAZY, optional=false) @JoinColumn(nullable=false, unique=true, updatable=false)
    private StoreOrder order;
    @Column(nullable=false, unique=true, updatable=false) private UUID operationId;
    @Column(nullable=false, updatable=false, precision=20, scale=2) private BigDecimal amount;
    @Column(nullable=false, updatable=false, length=3) private String currency;
    @Column(updatable=false) private String originalTransactionRef;
    @Column private String refundTransactionRef;
    @Enumerated(EnumType.STRING) @Column(nullable=false, length=30) private RefundState state;
}
