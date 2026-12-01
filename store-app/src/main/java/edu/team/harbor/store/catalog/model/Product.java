package edu.team.harbor.store.catalog.model;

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
import org.hibernate.annotations.Check;

@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Check(constraints = "unit_price >= 0")
@Table(name = "product")
public class Product extends AuditedEntity {

    @NotBlank @Size(max = 100)
    @Column(nullable = false, unique = true, length = 100)
    private String sku;

    @NotBlank @Size(max = 255)
    @Column(nullable = false)
    private String name;

    @Size(max = 2000)
    @Column(length = 2000)
    private String description;

    @NotNull @DecimalMin("0.00") @Digits(integer = 12, fraction = 2)
    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal unitPrice;

    @NotBlank @Pattern(regexp = "[A-Z]{3}")
    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false)
    private boolean active = true;



    public Product(String sku, String name, BigDecimal unitPrice, String currency) {
        this.sku = sku;
        this.name = name;
        this.unitPrice = unitPrice;
        this.currency = currency;
    }

}
