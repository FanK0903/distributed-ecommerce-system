package edu.team.harbor.warehouse.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.util.UUID;

@Getter
@NoArgsConstructor
@Entity
@Table(name = "stock_item", uniqueConstraints = {
        @UniqueConstraint(columnNames = {"warehouse_id", "product_id"})
})
public class StockItem extends AuditedEntity {
    @NotNull @Column(name = "warehouse_id", nullable = false, updatable = false)
    private UUID warehouseId;

    @NotNull @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @NotBlank @Size(max = 100) @Column(nullable = false, updatable = false, length = 100)
    private String sku;

    @Min(0) @Column(name = "on_hand", nullable = false)
    private int onHand;

    @Min(0) @Column(nullable = false)
    private int reserved;

    public StockItem(UUID warehouseId, UUID productId, String sku, int onHand) {
        this.warehouseId = warehouseId;
        this.productId = productId;
        this.sku = sku;
        this.onHand = onHand;
    }

    public int available() {
        return onHand - reserved;
    }

    public void reserve(int quantity) {
        if (quantity <= 0 || available() < quantity) throw new IllegalStateException("Insufficient stock.");
        reserved += quantity;
    }

    public void commit(int quantity) {
        if (quantity <= 0 || reserved < quantity || onHand < quantity) throw new IllegalStateException("Invalid stock commit.");
        onHand -= quantity;
        reserved -= quantity;
    }

    public void release(int quantity) {
        if (quantity <= 0 || reserved < quantity) throw new IllegalStateException("Invalid stock release.");
        reserved -= quantity;
    }

    public void restore(int quantity) {
        if (quantity <= 0 || onHand > Integer.MAX_VALUE - quantity) throw new IllegalStateException("Invalid stock restoration.");
        onHand += quantity;
    }
}
