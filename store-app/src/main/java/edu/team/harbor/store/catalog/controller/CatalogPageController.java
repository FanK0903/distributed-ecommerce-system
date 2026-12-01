package edu.team.harbor.store.catalog.controller;

import edu.team.harbor.store.catalog.service.ProductService;
import edu.team.harbor.store.order.dto.CreateOrderRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@Controller
public class CatalogPageController {
    private final ProductService products;
    public CatalogPageController(ProductService products) { this.products = products; }
    @GetMapping("/products")
    public String list(@RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("products", products.findAll(page, 20));
        return "products";
    }
    @GetMapping("/products/{id}")
    public String detail(@PathVariable UUID id, Model model) {
        model.addAttribute("product", products.findById(id));
        model.addAttribute("orderRequest", new CreateOrderRequest(id, 1, "", ""));
        model.addAttribute("requestKey", UUID.randomUUID().toString());
        return "product";
    }
}
