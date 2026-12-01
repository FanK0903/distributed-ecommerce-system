package edu.team.harbor.store.order.service;

import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class WarehouseAllocationService {
    public Map<UUID, Integer> allocate(int quantity, Map<UUID, Integer> available) {
        if (quantity <= 0 || available.values().stream().anyMatch(v -> v == null || v < 0)) throw new IllegalArgumentException("Invalid stock allocation.");
        var sorted = new TreeMap<>(available);
        for (var entry : sorted.entrySet()) if (entry.getValue() >= quantity) return Map.of(entry.getKey(), quantity);
        Map<UUID, Integer> result = new LinkedHashMap<>(); int remaining = quantity;
        for (var entry : sorted.entrySet()) {
            int take = Math.min(remaining, entry.getValue());
            if (take > 0) { result.put(entry.getKey(), take); remaining -= take; }
            if (remaining == 0) return result;
        }
        return Map.of();
    }
}
