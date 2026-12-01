package edu.team.harbor.warehouse.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.util.UUID;

@Component
public class WarehouseIdentity {
    private final UUID warehouseId;
    private final String instanceId;

    public WarehouseIdentity(@Value("${harbor.warehouse-id}") UUID warehouseId,
            @Value("${harbor.instance-id}") String instanceId) {
        this.warehouseId = warehouseId;
        this.instanceId = instanceId;
    }

    public UUID warehouseId() { return warehouseId; }
    public String instanceId() { return instanceId; }
}
