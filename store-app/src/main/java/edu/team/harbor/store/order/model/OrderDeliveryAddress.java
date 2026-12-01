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
@Table(name = "order_delivery_address", uniqueConstraints = {@UniqueConstraint(columnNames = {"order_id"})})
public class OrderDeliveryAddress extends AuditedEntity {
    @NotNull @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @NotNull @Column(name = "address_line", updatable = false, nullable = false, length = 255)
    private String addressLine;

    @NotNull @Column(name = "city", updatable = false, nullable = false, length = 255)
    private String city;

    @NotNull @Column(name = "postal_code", updatable = false, nullable = false, length = 255)
    private String postalCode;

    @NotNull @Column(name = "country_code", updatable = false, nullable = false, length = 2)
    private String countryCode;
}
