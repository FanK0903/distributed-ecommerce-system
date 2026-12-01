package edu.team.harbor.integration.full;

import com.fasterxml.jackson.databind.*;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.StoreApplication;
import edu.team.harbor.bank.BankApplication;
import edu.team.harbor.warehouse.WarehouseApplication;
import edu.team.harbor.delivery.DeliveryApplication;
import edu.team.harbor.email.EmailApplication;
import edu.team.harbor.store.catalog.model.Product;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import edu.team.harbor.bank.repository.*;
import edu.team.harbor.bank.model.TransactionRecord;
import edu.team.harbor.warehouse.repository.StockItemRepository;
import edu.team.harbor.warehouse.model.StockItem;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.DriverManager;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

/** Isolated database fixtures seed initial data and inspect ORM state; actual JARs execute every workflow. */
@Tag("full-system") @TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
abstract class AbstractFullSystemFixture {
    static final UUID A = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    static final UUID B = UUID.fromString("00000000-0000-4000-8000-00000000000b");
    final String vhost = "harbor.full-test." + UUID.randomUUID();
    final String token = UUID.randomUUID().toString();
    final Path evidence = Path.of("build", "full-system-evidence", vhost);
    final Map<String,ConfigurableApplicationContext> contexts = new LinkedHashMap<>();
    final Map<String,Integer> ports = new LinkedHashMap<>();
    final Map<String,Process> processes = new LinkedHashMap<>();
    final List<Map<String,Object>> facts = new ArrayList<>();
    final HttpClient operator = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    ObjectMapper mapper;
    BankResponseProxy bankLink;
    CachingConnectionFactory connection;
    RabbitAdmin broker;
    boolean vhostCreated;
    int launches;
    boolean pauseStoreWorkflow;
    Customer customer, poorCustomer;
    record Customer(HttpClient client, String csrfHeader, String csrfToken) { }

    @BeforeAll void prepare() throws Exception {
        Files.createDirectories(evidence);
        for (String name : List.of("store", "bank", "warehouse_a", "warehouse_b", "delivery", "email")) {
            guard(name); int port; do { port = freePort(); } while (ports.containsValue(port)); ports.put(name, port);
        }
        System.out.println("FULL_TEST_PROGRESS phase=database-guards-complete");
        fixture("store", StoreApplication.class); fixture("bank", BankApplication.class);
        fixture("warehouse_a", WarehouseApplication.class); fixture("warehouse_b", WarehouseApplication.class);
        fixture("delivery", DeliveryApplication.class); fixture("email", EmailApplication.class);
        mapper = bean("store", ObjectMapper.class);
        try (var c = DriverManager.getConnection(env("FULL_STORE_DB_URL"), env("FULL_STORE_DB_USERNAME"), env("FULL_STORE_DB_PASSWORD"))) {
            edu.team.harbor.bootstrap.SessionSchemaInitializer.initialize(c, "harbor_store_full_test");
        }
        var policy = new edu.team.harbor.delivery.model.SimulationPolicy(); policy.setStageDelayMs(400); policy.setLossProbability(0);
        bean("delivery", edu.team.harbor.delivery.repository.SimulationPolicyRepository.class).saveAndFlush(policy);
        new TransactionTemplate(bean("store", PlatformTransactionManager.class)).executeWithoutResult(status -> {
            for (var warehouse : bean("store", WarehouseRegistryRepository.class).findAll()) {
                warehouse.setBaseUrl("http://127.0.0.1:" + ports.get(warehouse.getWarehouseId().equals(A) ? "warehouse_a" : "warehouse_b"));
            }
        });
        docker("add_vhost", vhost); vhostCreated = true;
        docker("set_permissions", "-p", vhost, env("FULL_RABBIT_USERNAME"), ".*", ".*", ".*");
        connection = new CachingConnectionFactory("127.0.0.1", 5672); connection.setUsername(env("FULL_RABBIT_USERNAME"));
        connection.setPassword(env("FULL_RABBIT_PASSWORD")); connection.setVirtualHost(vhost); broker = new RabbitAdmin(connection);
        bankLink = new BankResponseProxy(ports.get("bank"));
        for (String name : List.of("bank", "warehouse_a", "warehouse_b", "delivery", "email", "store")) start(name);
        customer = login("customer"); poorCustomer = login("customer2");
    }
    void fixture(String name, Class<?> application) {
        System.out.println("FULL_TEST_PROGRESS phase=fixture service=" + name);
        var args = new ArrayList<>(List.of("--spring.datasource.url=" + env(prefix(name) + "_DB_URL"),
                "--spring.datasource.username=" + env(prefix(name) + "_DB_USERNAME"), "--spring.datasource.password=" + env(prefix(name) + "_DB_PASSWORD"),
                "--spring.jpa.hibernate.ddl-auto=create-drop", "--spring.datasource.hikari.maximum-pool-size=2", "--harbor.messaging.enabled=false",
                "--harbor.workflow.enabled=false", "--harbor.normal-orders.enabled=false", "--harbor.delivery.scheduling-enabled=false",
                "--harbor.email.sending-enabled=false", "--harbor.demo-seed.enabled=" + (name.equals("store") || name.equals("bank")), "--harbor.demo-seed.password=demo-only-test-password",
                "--INTERNAL_SERVICE_TOKEN=" + token, "--harbor.internal-service-token=" + token,
                "--management.endpoint.health.group.readiness.include=readinessState,db",
                "--spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration,org.springframework.boot.autoconfigure.session.SessionAutoConfiguration"));
        if (name.startsWith("warehouse")) args.add("--harbor.warehouse-id=" + (name.endsWith("a") ? A : B));
        contexts.put(name, new SpringApplicationBuilder(application).web(WebApplicationType.NONE).run(args.toArray(String[]::new)));
    }
    long settledEmailCommands(UUID messageId) {
        try (var logs = Files.list(evidence)) {
            return logs.filter(p -> p.getFileName().toString().startsWith("email-") && p.toString().endsWith(".log")).mapToLong(p -> {
                try { return Files.readAllLines(p).stream().filter(line -> line.contains("eventType=EMAIL_COMMAND_SETTLED messageId=" + messageId)).count(); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            }).sum();
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }
    UUID product(int a, int b) {
        var p = bean("store", ProductRepository.class).saveAndFlush(new Product("FULL-" + UUID.randomUUID(), "Acceptance product", new BigDecimal("1.00"), "AUD"));
        if (a >= 0) bean("warehouse_a", StockItemRepository.class).saveAndFlush(new StockItem(A, p.getId(), p.getSku(), a));
        if (b >= 0) bean("warehouse_b", StockItemRepository.class).saveAndFlush(new StockItem(B, p.getId(), p.getSku(), b));
        return p.getId();
    }
    UUID create(Customer who, UUID product, int quantity) throws Exception {
        var body = Map.of("productId", product, "quantity", quantity, "recipientEmail", "customer@example.test", "deliveryAddress", "1 University Avenue", "city", "Sydney", "postalCode", "2006", "countryCode", "AU");
        var response = mutate(who, "/api/v1/orders", mapper.writeValueAsString(body));
        assertEquals(202, response.statusCode(), response.body()); return UUID.fromString(mapper.readTree(response.body()).path("id").asText());
    }
    HttpResponse<String> mutate(Customer who, String path, String body) throws Exception {
        return who.client().send(HttpRequest.newBuilder(storeUri(path)).timeout(Duration.ofSeconds(15)).header(who.csrfHeader(), who.csrfToken())
                .header("Content-Type", "application/json").header("Idempotency-Key", UUID.randomUUID().toString()).POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    Customer login(String name) throws Exception {
        var http = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(3)).build();
        var form = http.send(HttpRequest.newBuilder(storeUri("/login")).GET().build(), HttpResponse.BodyHandlers.ofString()).body();
        var matcher = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(form); assertTrue(matcher.find());
        var response = http.send(HttpRequest.newBuilder(storeUri("/login")).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("username=" + name + "&password=demo-only-test-password&_csrf=" + URLEncoder.encode(matcher.group(1), StandardCharsets.UTF_8))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(302, response.statusCode());
        var session = mapper.readTree(http.send(HttpRequest.newBuilder(storeUri("/api/v1/session")).GET().build(), HttpResponse.BodyHandlers.ofString()).body());
        return new Customer(http, session.path("csrfHeader").asText(), session.path("csrfToken").asText());
    }
    void completed(UUID order) throws Exception { await(() -> orderState(order) == OrderStatus.COMPLETED, 100, "Order delivery: " + order); sent(order, 3); }
    void cancelled(UUID order) throws Exception {
        await(() -> bean("store", CancellationRecordRepository.class).findByOrderId(order).map(CancellationRecord::isComplete).orElse(false), 110, "Complete compensation: " + order);
        assertEquals(OrderStatus.CANCELLED, orderState(order)); sent(order, 2);
    }
    void sent(UUID order, int minimum) throws Exception { await(() -> notices(order).size() >= minimum && notices(order).stream().allMatch(n -> n.getStatus() == NotificationStatus.SENT), 80, "All notifications SENT: " + order); }
    List<edu.team.harbor.store.notification.model.NotificationRecord> notices(UUID order) { return bean("store", NotificationRecordRepository.class).findByOrderId(order); }
    List<TransactionRecord> transactions(UUID order) { return bean("bank", TransactionRecordRepository.class).findAll().stream().filter(t -> t.getOrderRef().equals(order)).toList(); }
    long successfulPayments(UUID order) { return transactions(order).stream().filter(t -> t.getType() == TransactionRecord.Type.PAYMENT && t.getStatus() == OperationStatus.SUCCEEDED).count(); }
    long plans(UUID order) { return bean("delivery", edu.team.harbor.delivery.repository.DeliveryPlanRepository.class).findAll().stream().filter(p -> p.getOrderId().equals(order)).count(); }
    BigDecimal balance() { return bean("bank", AccountRepository.class).findById("customer-account").orElseThrow().getBalance(); }
    List<OrderAllocation> allocations(UUID order) { return bean("store", OrderAllocationRepository.class).findByOrderIdOrderByWarehouseIdAsc(order); }
    OrderStatus orderState(UUID order) { return bean("store", StoreOrderRepository.class).findById(order).orElseThrow().getStatus(); }
    boolean unknownPayment(UUID order) { return bean("store", ExternalOperationRepository.class).findByOrderIdAndBusinessKey(order, "normal:payment").map(p -> p.getState() == OperationState.UNKNOWN).orElse(false); }
    StockItem stock(String name, UUID product) { return bean(name, StockItemRepository.class).findByWarehouseIdAndProductId(name.endsWith("a") ? A : B, product).orElseThrow(); }
    void assertStock(UUID product, int a, int b) { assertEquals(a, stock("warehouse_a", product).getOnHand()); assertEquals(b, stock("warehouse_b", product).getOnHand()); assertEquals(0, stock("warehouse_a", product).getReserved()); assertEquals(0, stock("warehouse_b", product).getReserved()); }
    void policy(String force, int delay) throws Exception {
        long version = mapper.readTree(internal("delivery", "/internal/v1/simulation", null).body()).path("revision").asLong();
        var body = new LinkedHashMap<String,Object>(); body.put("operationId", UUID.randomUUID()); body.put("expectedRevision", version); body.put("actor", "full-system-test"); body.put("reason", "Isolated acceptance");
        body.put("stageDelayMs", delay); body.put("lossProbability", 0); body.put("stageProbabilities", Map.of()); body.put("forcedLossAfter", force);
        var response = internal("delivery", "/internal/v1/simulation", mapper.writeValueAsString(body)); assertEquals(200, response.statusCode(), response.body());
    }
    HttpResponse<String> internal(String name, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ports.get(name) + path)).timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + token);
        if (body == null) request.GET(); else request.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
        return operator.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
    boolean submittedDefaults() { return false; }
    List<String> extraArguments(String name) { return List.of(); }
    void start(String name) throws Exception {
        System.out.println("FULL_TEST_PROGRESS phase=starting service=" + name);
        String module = name.startsWith("warehouse") ? "warehouse" : name;
        Path log = evidence.resolve(name + "-" + (++launches) + ".log");
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Dfile.encoding=UTF-8", "-Xms48m", "-Xmx192m", "-jar", System.getProperty("full.jar." + module),
                "--server.address=127.0.0.1", "--server.port=" + ports.get(name), "--spring.jpa.hibernate.ddl-auto=validate", "--harbor.demo-seed.enabled=false", "--spring.datasource.hikari.maximum-pool-size=3",
                "--logging.charset.console=UTF-8", "--harbor.delivery.simulation-control-enabled=true"));
        if (!submittedDefaults()) args.addAll(List.of("--harbor.infrastructure.max-attempts=20", "--harbor.integration.max-attempts=20"));
        if (name.equals("store")) { args.add("--harbor.workflow.enabled=" + !pauseStoreWorkflow); args.add("--harbor.normal-orders.enabled=true"); args.add("--harbor.integration.bank-base-url=http://127.0.0.1:" + bankLink.port()); args.add("--harbor.integration.delivery-base-url=http://127.0.0.1:" + ports.get("delivery")); }
        if (name.startsWith("warehouse")) args.add("--harbor.warehouse-id=" + (name.endsWith("a") ? A : B));
        for (String argument : extraArguments(name)) {
            String key = argument.split("=", 2)[0] + "=";
            args.removeIf(existing -> existing.startsWith(key)); args.add(argument);
        }
        var builder = new ProcessBuilder(args); var environment = builder.environment();
        for (String key : List.of("URL", "USERNAME", "PASSWORD")) environment.put("DB_" + key, env(prefix(name) + "_DB_" + key));
        environment.put("INTERNAL_SERVICE_TOKEN", token); environment.put("RABBITMQ_HOST", "127.0.0.1"); environment.put("RABBITMQ_PORT", "5672");
        environment.put("RABBITMQ_USERNAME", env("FULL_RABBIT_USERNAME")); environment.put("RABBITMQ_PASSWORD", env("FULL_RABBIT_PASSWORD")); environment.put("RABBITMQ_VIRTUAL_HOST", vhost);
        var process = builder.redirectErrorStream(true).redirectOutput(log.toFile()).start(); processes.put(name, process);
        await(() -> {
            if (!process.isAlive()) throw new AssertionError("Application exited: " + log);
            try { return operator.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ports.get(name) + "/actuator/health/readiness")).timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 200; }
            catch (Exception unavailable) { return false; }
        }, 100, "Readiness " + log);
        System.out.println("FULL_TEST_PROGRESS phase=ready service=" + name);
    }
    void stop(String name) throws Exception { Process p = processes.remove(name); if (p != null && p.isAlive()) { p.destroy(); if (!p.waitFor(8, TimeUnit.SECONDS)) { p.destroyForcibly(); assertTrue(p.waitFor(8, TimeUnit.SECONDS)); } } }
    void record(String scenario, UUID order) throws Exception {
        var fact = new LinkedHashMap<String,Object>(); fact.put("scenario", scenario); fact.put("orderId", order); fact.put("status", orderState(order)); fact.put("at", Instant.now());
        fact.put("payments", successfulPayments(order)); fact.put("deliveryPlans", plans(order)); fact.put("bankTransactions", transactions(order).stream().map(t -> Map.of("operationId", t.getOperationId(), "type", t.getType(), "status", t.getStatus(), "amount", t.getAmount(), "transactionRef", Objects.toString(t.getTransactionRef(), ""))).toList());
        UUID product = bean("store", StoreOrderRepository.class).findById(order).orElseThrow().getProduct().getId();
        fact.put("productId", product); fact.put("customerBalance", balance());
        var inventory = new LinkedHashMap<String,Object>();
        for (String name : List.of("warehouse_a", "warehouse_b")) {
            var item = bean(name, StockItemRepository.class).findByWarehouseIdAndProductId(name.endsWith("a") ? A : B, product);
            inventory.put(name, item.<Object>map(i -> Map.of("onHand", i.getOnHand(), "reserved", i.getReserved(), "available", i.available())).orElse(Map.of("stocked", false)));
        }
        fact.put("warehouseInventory", inventory);
        fact.put("allocations", allocations(order).stream().map(a -> Map.of("warehouseId", a.getWarehouseId(), "quantity", a.getQuantity(), "state", a.getState(), "reserveOperationId", a.getReserveOperationId())).toList());
        fact.put("notifications", notices(order).stream().map(n -> Map.of("notificationId", n.getNotificationId(), "status", n.getStatus())).toList());
        facts.add(fact); Files.writeString(evidence.resolve(scenario + ".json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(fact));
    }
    <T> T bean(String name, Class<T> type) { return contexts.get(name).getBean(type); }
    URI storeUri(String path) { return URI.create("http://127.0.0.1:" + ports.get("store") + path); }
    static String prefix(String name) { return "FULL_" + name.toUpperCase(Locale.ROOT); }
    static String env(String name) { var value = System.getenv(name); if (value == null || value.isBlank()) throw new IllegalStateException("Explicit test environment required: " + name); return value; }
    static void guard(String name) throws Exception {
        String url = env(prefix(name) + "_DB_URL"); if (!url.startsWith("jdbc:postgresql://")) throw new IllegalStateException("PostgreSQL test URL required"); var uri = URI.create(url.substring(5));
        if (!"127.0.0.1".equals(uri.getHost()) || uri.getPort() != 5433 || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null || !("/harbor_" + name + "_full_test").equals(uri.getPath())) throw new IllegalStateException("Refusing unsafe test database");
        try (var c = DriverManager.getConnection(url, env(prefix(name) + "_DB_USERNAME"), env(prefix(name) + "_DB_PASSWORD"))) {
            if (!("harbor_" + name + "_full_test").equals(c.getCatalog())) throw new IllegalStateException("Actual test catalog mismatch");
        }
    }
    static int freePort() throws Exception { try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { return socket.getLocalPort(); } }
    static void await(BooleanSupplier condition, int seconds, String reason) throws Exception { long until = System.nanoTime() + Duration.ofSeconds(seconds).toNanos(); do { if (condition.getAsBoolean()) return; Thread.sleep(150); } while (System.nanoTime() < until); fail(reason); }
    static void docker(String... values) throws Exception { var args = new ArrayList<>(List.of("docker", "exec", "harbor-rabbitmq", "rabbitmqctl")); args.addAll(List.of(values)); var p = new ProcessBuilder(args).redirectErrorStream(true).start(); p.getInputStream().transferTo(java.io.OutputStream.nullOutputStream()); if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) throw new IllegalStateException("Isolated vhost operation failed"); }
    @AfterAll void cleanup() throws Exception {
        for (String name : new ArrayList<>(processes.keySet())) stop(name);
        if (bankLink != null) bankLink.close(); if (connection != null) connection.destroy();
        if (vhostCreated) docker("delete_vhost", vhost);
        var reverse = new ArrayList<>(contexts.values()); Collections.reverse(reverse); for (var context : reverse) context.close();
        if (mapper != null) Files.writeString(evidence.resolve("summary.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("scenariosRecorded", facts.size(), "processesStopped", processes.isEmpty(), "isolatedVhostDeleted", vhostCreated, "realSixProcessWorkflows", true)));
    }
}
