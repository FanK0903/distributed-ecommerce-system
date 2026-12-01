package edu.team.harbor.store.order.integration;

import edu.team.harbor.store.order.repository.WarehouseRegistryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.net.URI;
import java.util.UUID;

@Service
public class WarehouseAddressService {
    private final WarehouseRegistryRepository warehouses;
    public WarehouseAddressService(WarehouseRegistryRepository warehouses) { this.warehouses = warehouses; }
    @Transactional(readOnly = true)
    public URI resolve(UUID id) {
        var warehouse = warehouses.findByWarehouseId(id).filter(w -> w.isEnabled())
                .orElseThrow(() -> new RemoteCallException(RemoteCallException.Kind.CONFIGURATION, "WAREHOUSE_NOT_REGISTERED"));
        URI uri = URI.create(warehouse.getBaseUrl());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getScheme().equals("http") || uri.getScheme().equals("https"))) {
            throw new RemoteCallException(RemoteCallException.Kind.CONFIGURATION, "WAREHOUSE_URL_INVALID");
        }
        return uri;
    }
}
