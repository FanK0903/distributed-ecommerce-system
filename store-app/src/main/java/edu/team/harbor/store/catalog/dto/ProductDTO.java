package edu.team.harbor.store.catalog.dto;

import edu.team.harbor.store.catalog.model.Product;
import java.math.BigDecimal;
import java.util.UUID;

public record ProductDTO(UUID id, String sku, String name, String description, BigDecimal unitPrice, String currency) {
    public ProductDTO(Product product) {
        this(product.getId(), product.getSku(), product.getName(), product.getDescription(), product.getUnitPrice(), product.getCurrency());
    }
}
