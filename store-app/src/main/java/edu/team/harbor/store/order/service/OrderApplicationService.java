package edu.team.harbor.store.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.team.harbor.store.auth.repository.UserAccountRepository;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.config.PayloadFingerprint;
import edu.team.harbor.store.errors.StoreException;
import edu.team.harbor.store.order.dto.*;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import jakarta.validation.Validator;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
public class OrderApplicationService {
    private static final Logger log = LoggerFactory.getLogger(OrderApplicationService.class);
    private final OrderDeliveryAddressRepository addresses;
    private final UserAccountRepository users;
    private final ProductRepository products;
    private final StoreOrderRepository orders;
    private final OrderSagaRepository sagas;
    private final OrderHistoryRepository history;
    private final Validator validator;
    private final ObjectMapper mapper;

    public OrderApplicationService(UserAccountRepository users, ProductRepository products, StoreOrderRepository orders,
            OrderSagaRepository sagas, OrderHistoryRepository history, Validator validator, ObjectMapper mapper, OrderDeliveryAddressRepository addresses) {
        this.addresses = addresses; this.users = users;
        this.products = products;
        this.orders = orders;
        this.sagas = sagas;
        this.history = history;
        this.validator = validator;
        this.mapper = mapper;
    }

    @Transactional
    public OrderDTO create(UUID userId, String key, CreateOrderRequest request, String correlationId) {
        if (key == null || !key.matches("[A-Za-z0-9._-]{1,100}") || request == null) {
            throw error("VALIDATION_ERROR", "A valid request key and order are required.", HttpStatus.BAD_REQUEST);
        }
        var violations = validator.validate(request);
        if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
        String fingerprint = fingerprint(request);
        // Serialize local acceptance for this customer, including concurrent retries.
        var customer = users.findByIdForUpdate(userId)
                .filter(u -> u.isEnabled() && u.getRole() == edu.team.harbor.store.auth.model.UserRole.CUSTOMER)
                .orElseThrow(() -> error("ACCESS_DENIED", "Access is denied.", HttpStatus.FORBIDDEN));
        var previous = orders.findByCustomerIdAndIdempotencyKey(userId, key);
        if (previous.isPresent()) {
            if (!previous.get().getRequestFingerprint().equals(fingerprint)) {
                throw error("IDEMPOTENCY_CONFLICT", "This request key was used for another order request.", HttpStatus.CONFLICT);
            }
            return new OrderDTO(previous.get());
        }
        var product = products.findById(request.getProductId()).filter(p -> p.isActive())
                .orElseThrow(() -> error("PRODUCT_NOT_FOUND", "Product is unavailable.", HttpStatus.NOT_FOUND));
        var order = orders.save(new StoreOrder(customer, product, request.getQuantity(), key, fingerprint,
                request.getRecipientEmail(), request.getDeliveryAddress()));
        var orderViolations = validator.validate(order);
        if (!orderViolations.isEmpty()) throw new ConstraintViolationException(orderViolations);
        if (request.getCity() != null) {
            var address = new OrderDeliveryAddress(); address.setOrder(order); address.setAddressLine(request.getDeliveryAddress()); address.setCity(request.getCity());
            address.setPostalCode(request.getPostalCode()); address.setCountryCode(request.getCountryCode()); addresses.save(address);
        }
        sagas.save(new OrderSaga(order));
        history.save(new OrderHistory(order, null, OrderStatus.PROCESSING, "LOCAL_ORDER_ACCEPTED", correlationId));
        orders.flush();
        log.info("eventType=LOCAL_ORDER_ACCEPTED orderId={} status=PROCESSING quantity={}", order.getId(), order.getQuantity());
        return new OrderDTO(order);
    }

    private String fingerprint(CreateOrderRequest request) {
        try {
            // A fixed field order covers user intent, independent of current catalog prices.
            return PayloadFingerprint.sha256(mapper.writeValueAsBytes(request.getCity() == null ? new Intent(request.getProductId(), request.getQuantity(), request.getRecipientEmail(), request.getDeliveryAddress())
                    : new ShippingIntent(request.getProductId(), request.getQuantity(), request.getRecipientEmail(), request.getDeliveryAddress(), request.getCity(), request.getPostalCode(), request.getCountryCode())));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot fingerprint order intent.", exception);
        }
    }
    private record ShippingIntent(UUID productId, int quantity, String recipientEmail, String deliveryAddress, String city, String postalCode, String countryCode) { }
    private record Intent(UUID productId, int quantity, String recipientEmail, String deliveryAddress) { }
    private StoreException error(String code, String message, HttpStatus status) {
        return new StoreException(code, message, status, null, false, true);
    }
}
