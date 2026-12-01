package edu.team.harbor.store.p02;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.team.harbor.bootstrap.SessionSchemaInitializer;
import edu.team.harbor.store.auth.repository.UserAccountRepository;
import edu.team.harbor.store.auth.service.HarborUserPrincipal;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.errors.StoreException;
import edu.team.harbor.store.order.dto.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.order.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.*;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

@Tag("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "harbor.messaging.enabled=false", "harbor.workflow.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.demo-seed.enabled=true", "harbor.demo-seed.password=demo-only-test-password",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState,db"})
class LocalStorePostgresTest {
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired UserAccountRepository users;
    @Autowired ProductRepository products;
    @Autowired StoreOrderRepository orders;
    @Autowired OrderSagaRepository sagas;
    @Autowired OrderHistoryRepository history;
    @Autowired ExternalOperationRepository operations;
    @Autowired OrderDeliveryAddressRepository addresses;
    @Autowired OrderApplicationService application;
    @Autowired OrderQueryService query;
    @Autowired JdbcIndexedSessionRepository sessions;
    @Autowired org.springframework.boot.CommandLineRunner demoSeed;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws Exception {
        String url = System.getenv("STORE_P02_TEST_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql:")
                || !"/harbor_store_p02_test".equals(URI.create(url.substring(5)).getPath())) {
            throw new IllegalStateException("P02 tests require the dedicated harbor_store_p02_test database.");
        }
        try (var connection = DriverManager.getConnection(url, System.getenv("STORE_TEST_DB_USERNAME"), System.getenv("STORE_TEST_DB_PASSWORD"))) {
            SessionSchemaInitializer.initialize(connection, "harbor_store_p02_test");
        }
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> System.getenv("STORE_TEST_DB_USERNAME"));
        properties.add("spring.datasource.password", () -> System.getenv("STORE_TEST_DB_PASSWORD"));
    }

    @Test
    void authenticationPagesAndCsrfBoundaries() throws Exception {
        var anonymous = browser();
        assertEquals(401, get(anonymous, "/api/v1/orders").statusCode());
        assertEquals(302, get(anonymous, "/products").statusCode());
        String token = loginToken(anonymous);
        assertEquals(403, postForm(anonymous, "/login", "username=customer&password=demo-only-test-password").statusCode());
        var wrong = postForm(anonymous, "/login", "username=customer&password=incorrect&_csrf=" + encode(token));
        assertTrue(wrong.headers().firstValue("Location").orElseThrow().endsWith("/login?error"));
        var client = login("customer");
        for (String path : List.of("/products", "/orders")) assertEquals(200, get(client, path).statusCode());
        assertEquals(403, get(client, "/internal/orders/diagnostics").statusCode());
        var noCsrf = client.send(HttpRequest.newBuilder(uri("/api/v1/orders"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}" )).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, noCsrf.statusCode());
        assertEquals("ACCESS_DENIED", mapper.readTree(noCsrf.body()).path("errorCode").asText());
        assertTrue(noCsrf.headers().firstValue("X-Correlation-Id").isPresent());
    }

    @Test
    void realApiAcceptsOnceAndIsolatesCustomers() throws Exception {
        var first = login("customer");
        var second = login("customer2");
        UUID productId = products.findBySku("HARBOR-MUG").orElseThrow().getId();
        var request = request(productId, 3);
        String key = UUID.randomUUID().toString();
        var accepted = postJson(first, key, mapper.writeValueAsString(request));
        assertEquals(202, accepted.statusCode(), accepted.body());
        var dto = mapper.readTree(accepted.body());
        String id = dto.path("id").asText();
        assertEquals(0, new BigDecimal("37.50").compareTo(dto.path("totalAmount").decimalValue()));
        assertEquals("PROCESSING", dto.path("status").asText());
        assertTrue(accepted.headers().firstValue("Location").orElseThrow().endsWith(id));
        assertEquals(id, mapper.readTree(postJson(first, key, mapper.writeValueAsString(request)).body()).path("id").asText());
        assertEquals(404, get(second, "/api/v1/orders/" + id).statusCode());
        assertFalse(get(second, "/api/v1/orders").body().contains(id));
        assertEquals(200, get(first, "/orders/" + id).statusCode());
        request.setQuantity(4);
        assertEquals(409, postJson(first, key, mapper.writeValueAsString(request)).statusCode());
        assertEquals(202, postJson(second, key, mapper.writeValueAsString(request)).statusCode());
    }

    @Test
    void malformedAndUntrustedInputsAreRejected() throws Exception {
        var client = login("customer");
        UUID id = products.findBySku("HARBOR-MUG").orElseThrow().getId();
        var request = request(id, 0);
        assertEquals(400, postJson(client, "zero", mapper.writeValueAsString(request)).statusCode());
        request.setQuantity(-1);
        assertEquals(400, postJson(client, "negative", mapper.writeValueAsString(request)).statusCode());
        request.setQuantity(1);
        String json = mapper.writeValueAsString(request);
        assertEquals(400, postJson(client, "decimal", json.replace("\"quantity\":1", "\"quantity\":1.5")).statusCode());
        assertEquals(400, postJson(client, "overflow", json.replace("\"quantity\":1", "\"quantity\":2147483648")).statusCode());
        assertEquals(400, postJson(client, "injection", json.substring(0, json.length() - 1) + ",\"totalAmount\":0,\"userId\":\"" + UUID.randomUUID() + "\"}").statusCode());
        assertEquals(400, postJson(client, "bad key", json).statusCode());
        assertEquals(400, get(client, "/api/v1/products?size=101").statusCode());
        assertEquals(404, postJson(client, "missing", mapper.writeValueAsString(request(UUID.randomUUID(), 1))).statusCode());
        var p = products.findById(id).orElseThrow();
        p.setActive(false); p = products.saveAndFlush(p);
        try {
            assertEquals(404, get(client, "/api/v1/products/" + id).statusCode());
            assertEquals(404, postJson(client, "inactive", json).statusCode());
        } finally { p.setActive(true); products.saveAndFlush(p); }
    }

    @Test
    void concurrentRetriesHaveOneOrderSagaAndHistory() throws Exception {
        UUID customer = users.findByUsername("customer").orElseThrow().getId();
        UUID product = products.findBySku("HARBOR-MUG").orElseThrow().getId();
        String key = UUID.randomUUID().toString();
        var ready = new CountDownLatch(4);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<OrderDTO>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) futures.add(pool.submit(() -> {
                ready.countDown(); start.await();
                return application.create(customer, key, request(product, 2), "concurrency-test");
            }));
            assertTrue(ready.await(10, TimeUnit.SECONDS)); start.countDown();
            Set<UUID> ids = new HashSet<>();
            for (var result : futures) ids.add(result.get(20, TimeUnit.SECONDS).id());
            assertEquals(1, ids.size());
            UUID id = ids.iterator().next();
            assertTrue(sagas.findByOrderId(id).isPresent());
            assertEquals(1, history.findByOrderIdOrderByCreatedAtAsc(id).size());
        } finally { start.countDown(); pool.shutdownNow(); }
    }

    @Test
    void retryKeepsPriceSnapshotAndChangedIntentConflicts() {
        UUID customer = users.findByUsername("customer").orElseThrow().getId();
        var product = products.findBySku("HARBOR-MUG").orElseThrow();
        String key = UUID.randomUUID().toString();
        var request = request(product.getId(), 2);
        var original = application.create(customer, key, request, "snapshot-test");
        BigDecimal oldPrice = product.getUnitPrice();
        product.setUnitPrice(new BigDecimal("99.00")); product.setActive(false); product = products.saveAndFlush(product);
        try {
            var retry = application.create(customer, key, request, "snapshot-retry");
            assertEquals(original.id(), retry.id());
            assertEquals(original.totalAmount(), retry.totalAmount());
            request.setDeliveryAddress("Changed address");
            assertEquals("IDEMPOTENCY_CONFLICT", assertThrows(StoreException.class,
                    () -> application.create(customer, key, request, "snapshot-conflict")).getErrorCode());
        } finally { product.setUnitPrice(oldPrice); product.setActive(true); products.saveAndFlush(product); }
    }

    @Test
    void historyFailureRollsBackWholeAcceptance() {
        UUID customer = users.findByUsername("customer").orElseThrow().getId();
        UUID product = products.findBySku("HARBOR-MUG").orElseThrow().getId();
        String key = UUID.randomUUID().toString();
        long orderCount = orders.count(), sagaCount = sagas.count(), historyCount = history.count();
        assertThrows(RuntimeException.class, () -> application.create(customer, key, request(product, 1), "!invalid-correlation!"));
        assertTrue(orders.findByCustomerIdAndIdempotencyKey(customer, key).isEmpty());
        assertEquals(orderCount, orders.count()); assertEquals(sagaCount, sagas.count()); assertEquals(historyCount, history.count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void sessionsPersistEraseCredentialsExpireAndLogout() throws Exception {
        var client = login("customer");
        var manager = (CookieManager) client.cookieHandler().orElseThrow();
        String encoded = manager.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("SESSION")).findFirst().orElseThrow().getValue();
        String sessionId = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        org.springframework.session.Session persisted = sessions.findById(sessionId);
        assertNotNull(persisted);
        SecurityContext context = persisted.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        var principal = (HarborUserPrincipal) context.getAuthentication().getPrincipal();
        assertNull(principal.getPassword());
        assertEquals(users.findByUsername("customer").orElseThrow().getId(), principal.getUserId());
        var sessionJson = mapper.readTree(get(client, "/api/v1/session").body());
        assertEquals(302, postForm(client, "/logout", "_csrf=" + encode(sessionJson.path("csrfToken").asText())).statusCode());
        assertNull(sessions.findById(sessionId));
        assertEquals(401, get(client, "/api/v1/orders").statusCode());
        var expiredClient = login("customer");
        var cookies = ((CookieManager) expiredClient.cookieHandler().orElseThrow()).getCookieStore().getCookies();
        String expiryId = new String(Base64.getDecoder().decode(cookies.stream().filter(c -> c.getName().equals("SESSION")).findFirst().orElseThrow().getValue()), StandardCharsets.UTF_8);
        org.springframework.session.Session expired = sessions.findById(expiryId);
        expired.setLastAccessedTime(Instant.now().minus(Duration.ofHours(1)));
        ((org.springframework.session.SessionRepository<org.springframework.session.Session>) (org.springframework.session.SessionRepository<?>) sessions).save(expired);
        assertEquals(401, get(expiredClient, "/api/v1/orders").statusCode());
    }

    @Test
    void disabledAccountsLoseExistingSessions() throws Exception {
        var client = login("customer2");
        var account = users.findByUsername("customer2").orElseThrow();
        account.setEnabled(false); account = users.saveAndFlush(account);
        try {
            assertEquals(401, get(client, "/api/v1/products").statusCode());
            var invalid = browser();
            String token = loginToken(invalid);
            assertTrue(postForm(invalid, "/login", "username=customer2&password=demo-only-test-password&_csrf=" + encode(token))
                    .headers().firstValue("Location").orElseThrow().endsWith("/login?error"));
        } finally { account.setEnabled(true); users.saveAndFlush(account); }
    }

    @ParameterizedTest @ValueSource(strings = {"0", "-1", "null", "1.5", "2147483648", "true", "\"2\"", "\" 2 \"", "\"+2\"", "\"\"",
            "2.0", "2e0", "-2147483649", "false", "{}", "[]", "[2]", "missing"})
    void quantityJsonErrorsLeaveNoPartialIntentAndDoNotConsumeTheKey(String raw) throws Exception {
        var client = login("customer"); UUID product = products.findBySku("HARBOR-MUG").orElseThrow().getId();
        var intent = request(product, 1); intent.setCity("Sydney"); intent.setPostalCode("2006"); intent.setCountryCode("AU");
        String key = UUID.randomUUID().toString(), valid = mapper.writeValueAsString(intent);
        assertTrue(valid.contains("\"quantity\":1"));
        String body;
        if (raw.equals("missing")) { ObjectNode tree = mapper.valueToTree(intent); tree.remove("quantity"); body = mapper.writeValueAsString(tree); }
        else body = valid.replace("\"quantity\":1", "\"quantity\":" + raw);
        long orderCount = orders.count(), sagaCount = sagas.count(), historyCount = history.count(), operationCount = operations.count(), addressCount = addresses.count();
        var rejected = postJson(client, key, body);
        assertEquals(400, rejected.statusCode(), rejected.body()); assertEquals("VALIDATION_ERROR", mapper.readTree(rejected.body()).path("errorCode").asText());
        assertEquals(orderCount, orders.count()); assertEquals(sagaCount, sagas.count()); assertEquals(historyCount, history.count());
        assertEquals(operationCount, operations.count()); assertEquals(addressCount, addresses.count());
        var accepted = postJson(client, key, valid); assertEquals(202, accepted.statusCode(), accepted.body());
        assertEquals(orderCount + 1, orders.count()); assertEquals(sagaCount + 1, sagas.count()); assertEquals(historyCount + 1, history.count());
        assertEquals(addressCount + 1, addresses.count()); assertEquals(operationCount, operations.count());
    }

    @Test
    void htmlFormPreservesKeyOnValidationAndAcceptsOrder() throws Exception {
        var client = login("customer");
        UUID product = products.findBySku("HARBOR-NOTEBOOK").orElseThrow().getId();
        var page = get(client, "/products/" + product);
        assertEquals(200, page.statusCode());
        String key = hidden(page.body(), "requestKey"), csrf = hidden(page.body(), "_csrf");
        String form = "productId=" + product + "&quantity=0&recipientEmail=customer%40example.test&deliveryAddress=Campus&city=Sydney&postalCode=2006&countryCode=AU&requestKey=" + key + "&_csrf=" + encode(csrf);
        long orderCount = orders.count(), sagaCount = sagas.count();
        for (String quantity : List.of("0", "-1", "1.5", "two", "", "2147483648")) {
            var invalid = postForm(client, "/orders", form.replace("quantity=0", "quantity=" + quantity));
            assertEquals(200, invalid.statusCode(), invalid.body()); assertEquals(key, hidden(invalid.body(), "requestKey"));
            assertEquals(orderCount, orders.count()); assertEquals(sagaCount, sagas.count());
        }
        var valid = postForm(client, "/orders", form.replace("quantity=0", "quantity=2"));
        assertEquals(302, valid.statusCode(), valid.body());
        assertTrue(valid.headers().firstValue("Location").orElseThrow().contains("/orders/"));
        var replay = postForm(client, "/orders", form.replace("quantity=0", "quantity=2"));
        assertEquals(valid.headers().firstValue("Location"), replay.headers().firstValue("Location"));
        String location = valid.headers().firstValue("Location").orElseThrow(), id = location.substring(location.lastIndexOf('/') + 1);
        var intent = new CreateOrderRequest(product, 2, "customer@example.test", "Campus");
        intent.setCity("Sydney"); intent.setPostalCode("2006"); intent.setCountryCode("AU");
        var jsonReplay = postJson(client, key, mapper.writeValueAsString(intent)); assertEquals(202, jsonReplay.statusCode(), jsonReplay.body());
        assertEquals(id, mapper.readTree(jsonReplay.body()).path("id").asText()); assertEquals(2, mapper.readTree(jsonReplay.body()).path("quantity").asInt());
        assertEquals(orderCount + 1, orders.count()); assertEquals(sagaCount + 1, sagas.count());
        intent.setQuantity(3); assertEquals(409, postJson(client, key, mapper.writeValueAsString(intent)).statusCode());
        assertEquals(orderCount + 1, orders.count()); assertEquals(sagaCount + 1, sagas.count());
    }

    @Test
    void demoSeedIsIdempotentAndUsesHashedCredentials() throws Exception {
        long userCount = users.count(), productCount = products.count();
        var account = users.findByUsername("customer").orElseThrow();
        String hash = account.getPasswordHash();
        demoSeed.run();
        assertEquals(userCount, users.count());
        assertEquals(productCount, products.count());
        assertEquals(hash, users.findByUsername("customer").orElseThrow().getPasswordHash());
        assertTrue(hash.startsWith("{bcrypt}"));
        assertNotEquals("demo-only-test-password", hash);
        assertEquals(200, get(login("customer2"), "/api/v1/products").statusCode());
    }

    @Test
    void changedRolesInvalidateSessionsAndAdminCannotPlaceCustomerOrders() throws Exception {
        var client = login("customer2");
        var account = users.findByUsername("customer2").orElseThrow();
        account.setRole(edu.team.harbor.store.auth.model.UserRole.ADMIN);
        account = users.saveAndFlush(account);
        try {
            assertEquals(401, get(client, "/api/v1/orders").statusCode());
            var admin = login("customer2");
            assertEquals(403, get(admin, "/api/v1/orders").statusCode());
            // No internal use case exists yet, but ADMIN passes its authorization gate.
            assertEquals(404, get(admin, "/internal/orders/diagnostics").statusCode());
        } finally {
            account.setRole(edu.team.harbor.store.auth.model.UserRole.CUSTOMER);
            users.saveAndFlush(account);
        }
    }

    private CreateOrderRequest request(UUID product, int quantity) {
        return new CreateOrderRequest(product, quantity, "customer@example.test", "University of Sydney, Camperdown");
    }
    private HttpClient browser() { return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(5)).build(); }
    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> postForm(HttpClient client, String path, String form) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }
    private String loginToken(HttpClient client) throws Exception { return hidden(get(client, "/login").body(), "_csrf"); }
    private HttpClient login(String username) throws Exception {
        var client = browser();
        var response = postForm(client, "/login", "username=" + username + "&password=demo-only-test-password&_csrf=" + encode(loginToken(client)));
        assertEquals(302, response.statusCode(), response.body());
        String destination=users.findByUsername(username).orElseThrow().getRole()==edu.team.harbor.store.auth.model.UserRole.ADMIN ? "/internal/diagnostics" : "/products";
        assertTrue(response.headers().firstValue("Location").orElseThrow().endsWith(destination));
        return client;
    }
    private HttpResponse<String> postJson(HttpClient client, String key, String json) throws Exception {
        JsonNode session = mapper.readTree(get(client, "/api/v1/session").body());
        return client.send(HttpRequest.newBuilder(uri("/api/v1/orders")).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("Idempotency-Key", key)
                .header(session.path("csrfHeader").asText(), session.path("csrfToken").asText())
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
    private String hidden(String html, String name) {
        var matcher = Pattern.compile("<input[^>]*name=\"" + name + "\"[^>]*value=\"([^\"]*)\"").matcher(html);
        assertTrue(matcher.find(), "Missing form field " + name);
        return matcher.group(1);
    }
    private String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
