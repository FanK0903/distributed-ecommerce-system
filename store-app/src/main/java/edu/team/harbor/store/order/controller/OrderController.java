package edu.team.harbor.store.order.controller;

import edu.team.harbor.store.auth.service.HarborUserPrincipal;
import edu.team.harbor.store.config.CorrelationIdFilter;
import edu.team.harbor.store.dto.PageDTO;
import edu.team.harbor.store.order.dto.*;
import edu.team.harbor.store.order.service.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {
    private final CancellationService cancellation;
    private final OrderApplicationService application;
    private final OrderQueryService query;
    public OrderController(OrderApplicationService application, OrderQueryService query, CancellationService cancellation) {
        this.cancellation=cancellation; this.application = application;
        this.query = query;
    }
    @PostMapping
    public ResponseEntity<OrderDTO> create(@AuthenticationPrincipal HarborUserPrincipal principal,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CreateOrderRequest request,
            HttpServletRequest servletRequest) {
        var order = application.create(principal.getUserId(), key, request,
                (String) servletRequest.getAttribute(CorrelationIdFilter.ATTRIBUTE));
        return ResponseEntity.accepted().location(URI.create("/api/v1/orders/" + order.id())).body(order);
    }
    @PostMapping("/{id}/cancellation")
    public ResponseEntity<OrderDTO> cancel(@AuthenticationPrincipal HarborUserPrincipal principal, @PathVariable UUID id) {
        return ResponseEntity.accepted().body(cancellation.request(principal.getUserId(),id));
    }
    @GetMapping
    public PageDTO<OrderDTO> list(@AuthenticationPrincipal HarborUserPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return query.list(principal.getUserId(), page, size);
    }
    @GetMapping("/{id}")
    public OrderDTO detail(@AuthenticationPrincipal HarborUserPrincipal principal, @PathVariable UUID id) {
        return query.detail(principal.getUserId(), id);
    }
}
