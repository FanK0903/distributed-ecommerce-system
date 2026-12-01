package edu.team.harbor.store.catalog.service;

import edu.team.harbor.store.catalog.dto.ProductDTO;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.dto.PageDTO;
import edu.team.harbor.store.errors.StoreException;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

// Adapted from tutorial-8 EmployeeService: repository queries and DTO mapping.
@Service
@Transactional(readOnly = true)
public class ProductService {
    private final ProductRepository products;
    public ProductService(ProductRepository products) { this.products = products; }

    public PageDTO<ProductDTO> findAll(int page, int size) {
        return PageDTO.from(products.findByActiveTrue(pageRequest(page, size, Sort.by("sku"))).map(ProductDTO::new));
    }

    public ProductDTO findById(UUID id) {
        return products.findById(id).filter(p -> p.isActive()).map(ProductDTO::new)
                .orElseThrow(() -> new StoreException("PRODUCT_NOT_FOUND", "Product is unavailable.", HttpStatus.NOT_FOUND, null, false, true));
    }

    public static PageRequest pageRequest(int page, int size, Sort sort) {
        if (page < 0 || size < 1 || size > 100) {
            throw new StoreException("VALIDATION_ERROR", "Page must be nonnegative and size between 1 and 100.", HttpStatus.BAD_REQUEST, null, false, true);
        }
        return PageRequest.of(page, size, sort);
    }
}
