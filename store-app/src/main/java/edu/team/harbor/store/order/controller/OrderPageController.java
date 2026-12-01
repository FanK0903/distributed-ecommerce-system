package edu.team.harbor.store.order.controller;

import edu.team.harbor.store.auth.service.HarborUserPrincipal;
import edu.team.harbor.store.catalog.service.ProductService;
import edu.team.harbor.store.config.CorrelationIdFilter;
import edu.team.harbor.store.errors.StoreException;
import edu.team.harbor.store.order.dto.CreateOrderRequest;
import edu.team.harbor.store.order.service.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@Controller
public class OrderPageController {
    private final CancellationService cancellation;
    private final OrderApplicationService application;
    private final OrderQueryService query;
    private final ProductService products;
    private final StoreText text;
    public OrderPageController(OrderApplicationService application, OrderQueryService query, ProductService products, CancellationService cancellation, StoreText text) {
        this.text=text;
        this.cancellation=cancellation; this.application = application;
        this.query = query;
        this.products = products;
    }
    @InitBinder("orderRequest")
    public void restrictFields(WebDataBinder binder) {
        binder.setAllowedFields("productId", "quantity", "recipientEmail", "deliveryAddress", "city", "postalCode", "countryCode");
    }
    @GetMapping("/orders")
    public String list(@AuthenticationPrincipal HarborUserPrincipal principal,
            @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("orders", query.list(principal.getUserId(), page, 20));
        return "orders";
    }
    @GetMapping("/orders/{id}")
    public String detail(@AuthenticationPrincipal HarborUserPrincipal principal, @PathVariable UUID id, Model model) {
        var order=query.detail(principal.getUserId(), id);
        model.addAttribute("order",order);
        model.addAttribute("liveUpdates",text.live(order));
        model.addAttribute("orderVersion",text.version(order));
        return "order";
    }
    @PostMapping("/orders/{id}/cancellation")
    public String cancel(@AuthenticationPrincipal HarborUserPrincipal principal, @PathVariable UUID id, org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        try {cancellation.request(principal.getUserId(),id);flash.addFlashAttribute("notice","Cancellation requested. Check the refund and stock confirmations below.");}
        catch(StoreException exception){if(exception.getStatus()!=HttpStatus.CONFLICT)throw exception;flash.addFlashAttribute("notice",exception.getMessage());}
        return "redirect:/orders/"+id;
    }
    @PostMapping("/orders")
    public String create(@AuthenticationPrincipal HarborUserPrincipal principal,
            @Valid @ModelAttribute("orderRequest") CreateOrderRequest request, BindingResult binding,
            @RequestParam String requestKey, HttpServletRequest servletRequest, Model model) {
        if (binding.hasErrors()) return invalid(request, requestKey, model);
        try {
            var order = application.create(principal.getUserId(), requestKey, request,
                    (String) servletRequest.getAttribute(CorrelationIdFilter.ATTRIBUTE));
            return "redirect:/orders/" + order.id();
        } catch (StoreException exception) {
            if (exception.getStatus() != HttpStatus.BAD_REQUEST && exception.getStatus() != HttpStatus.CONFLICT) throw exception;
            binding.reject("order", exception.getMessage());
            servletRequest.setAttribute("orderFailureStatus", exception.getStatus().value());
            return invalid(request, requestKey, model);
        }
    }
    private String invalid(CreateOrderRequest request, String key, Model model) {
        if (request.getProductId() == null) throw new StoreException("VALIDATION_ERROR", "Choose a product.", HttpStatus.BAD_REQUEST, null, false, true);
        model.addAttribute("product", products.findById(request.getProductId()));
        model.addAttribute("requestKey", key);
        return "product";
    }
}
