package edu.team.harbor.warehouse.repository;

import edu.team.harbor.warehouse.model.StockItem;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.*;

public interface StockItemRepository extends JpaRepository<StockItem, UUID> {
    Optional<StockItem> findByWarehouseIdAndProductId(UUID warehouseId, UUID productId);
    Optional<StockItem> findByWarehouseIdAndSku(UUID warehouseId, String sku);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from StockItem s where s.warehouseId=:warehouseId and s.productId=:productId")
    Optional<StockItem> findForUpdate(@Param("warehouseId") UUID warehouseId,
            @Param("productId") UUID productId);
}
