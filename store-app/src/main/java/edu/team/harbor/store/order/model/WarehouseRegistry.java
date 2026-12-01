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
@Table(name = "warehouse_registry")
public class WarehouseRegistry extends AuditedEntity {

    @NotNull
    @Column(nullable = false, unique = true)
    private UUID warehouseId;

    @NotBlank @Size(max = 100)
    @Column(nullable = false, unique = true, length = 100)
    private String code;

    @NotBlank @Size(max = 500) @Pattern(regexp = "https?://[^ ]+")
    @Column(nullable = false, length = 500)
    private String baseUrl;

    @Column(nullable = false)
    private boolean enabled = true;



    public WarehouseRegistry(UUID warehouseId, String code, String baseUrl) {
        this.warehouseId = warehouseId;
        this.code = code;
        this.baseUrl = baseUrl;
    }

}
