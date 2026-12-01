package edu.team.harbor.store.catalog.controller;

import edu.team.harbor.store.catalog.dto.ProductDTO;
import edu.team.harbor.store.catalog.service.ProductService;
import edu.team.harbor.store.dto.PageDTO;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

// Adapted from tutorial-8 EmployeeController; authenticated, same-origin access.
@RestController
@RequestMapping("/api/v1/products")
public class ProductController {
    private final ProductService products;
    public ProductController(ProductService products) { this.products = products; }
    @GetMapping
    public PageDTO<ProductDTO> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return products.findAll(page, size);
    }
    @GetMapping("/{id}")
    public ProductDTO detail(@PathVariable UUID id) { return products.findById(id); }
}
