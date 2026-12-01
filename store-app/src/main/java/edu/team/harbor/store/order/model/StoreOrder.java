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
import edu.team.harbor.store.auth.model.UserAccount;
import edu.team.harbor.store.catalog.model.Product;

@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@org.hibernate.annotations.Check(constraints = "quantity > 0 and unit_price_snapshot >= 0 and total_amount = unit_price_snapshot * quantity")
@Table(name = "store_order", uniqueConstraints = @UniqueConstraint(name = "uk_order_user_request", columnNames = {"user_id", "idempotency_key"}),
        indexes = @Index(name = "idx_order_user_created", columnList = "user_id,created_at"))
public class StoreOrder extends AuditedEntity {

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private UserAccount customer;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false, updatable = false)
    private Product product;

    @Positive
    @Column(nullable = false, updatable = false)
    private int quantity;

    @NotBlank
    @Column(nullable = false, updatable = false)
    private String productNameSnapshot;

    @NotNull @DecimalMin("0.00") @Digits(integer = 12, fraction = 2)
    @Column(nullable = false, updatable = false, precision = 14, scale = 2)
    private BigDecimal unitPriceSnapshot;

    @NotNull @DecimalMin("0.00") @Digits(integer = 18, fraction = 2)
    @Column(nullable = false, updatable = false, precision = 20, scale = 2)
    private BigDecimal totalAmount;

    @NotBlank @Pattern(regexp = "[A-Z]{3}")
    @Column(nullable = false, updatable = false, length = 3)
    private String currency;

    @NotBlank @Email
    @Column(nullable = false, updatable = false, length = 254)
    private String recipientEmail;

    @NotBlank @Size(max = 1000)
    @Column(nullable = false, updatable = false, length = 1000)
    private String deliveryAddressSnapshot;

    @NotBlank @Size(max = 100)
    @Column(nullable = false, updatable = false, length = 100)
    private String idempotencyKey;

    @NotBlank @Pattern(regexp = "[a-f0-9]{64}")
    @Column(nullable = false, updatable = false, length = 64)
    private String requestFingerprint;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private OrderStatus status = OrderStatus.PROCESSING;

    @Column(nullable = false)
    private boolean cancelRequested;



    public StoreOrder(UserAccount customer, Product product, int quantity, String idempotencyKey,
            String requestFingerprint, String recipientEmail, String deliveryAddressSnapshot) {
        this.customer = customer;
        this.product = product;
        this.quantity = quantity;
        this.idempotencyKey = idempotencyKey;
        this.requestFingerprint = requestFingerprint;
        this.recipientEmail = recipientEmail;
        this.deliveryAddressSnapshot = deliveryAddressSnapshot;
        this.productNameSnapshot = product.getName();
        this.unitPriceSnapshot = product.getUnitPrice();
        this.currency = product.getCurrency();
        this.totalAmount = product.getUnitPrice().multiply(BigDecimal.valueOf(quantity));
    }

}
