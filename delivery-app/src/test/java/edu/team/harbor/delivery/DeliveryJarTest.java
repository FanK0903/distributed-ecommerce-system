package edu.team.harbor.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import edu.team.harbor.contracts.*;
import edu.team.harbor.delivery.dto.PolicyUpdate;
import edu.team.harbor.delivery.model.SimulationPolicy;
import edu.team.harbor.delivery.repository.SimulationPolicyRepository;
import edu.team.harbor.deliverybootstrap.DeliverySchemaInitializer;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.*;

@Tag("runtime")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeliveryJarTest {
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final String token = UUID.randomUUID().toString();
    private Process process;
    private String databaseUrl;
    private int port;
    private Path evidence;
    private CachingConnectionFactory brokerConnection;
    private RabbitAdmin brokerAdmin;
    private RabbitTemplate broker;
    private final String exchange = "delivery-runtime-" + UUID.randomUUID();
    private final String queue = exchange + ".events";

    @BeforeAll
    void initializeIsolatedDatabase() throws Exception {
        databaseUrl = required("DELIVERY_RUNTIME_DB_URL");
        if (!databaseUrl.startsWith("jdbc:postgresql://")) throw new IllegalStateException("Dedicated runtime PostgreSQL URL required.");
        URI uri = URI.create(databaseUrl.substring(5));
        if (!"/harbor_delivery_runtime_test".equals(uri.getPath()) || uri.getQuery() != null || uri.getUserInfo() != null) {
            throw new IllegalStateException("Refusing runtime test outside harbor_delivery_runtime_test.");
        }
        boolean empty;
        try (var connection = DriverManager.getConnection(databaseUrl, required("DELIVERY_RUNTIME_DB_USERNAME"), required("DELIVERY_RUNTIME_DB_PASSWORD"))) {
            empty = DeliverySchemaInitializer.inspectSchema(connection, "harbor_delivery_runtime_test");
        }
        try (var context = new SpringApplicationBuilder(DeliverySchemaInitializer.PersistenceBootstrap.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=" + databaseUrl, "--spring.datasource.username=" + required("DELIVERY_RUNTIME_DB_USERNAME"),
                "--spring.datasource.password=" + required("DELIVERY_RUNTIME_DB_PASSWORD"),
                "--spring.jpa.hibernate.ddl-auto=" + (empty ? "create-only" : "validate"),
                "--spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true",
                "--management.endpoint.health.group.readiness.include=readinessState,db")) {
            var policies = context.getBean(SimulationPolicyRepository.class);
            if (empty) policies.saveAndFlush(new SimulationPolicy());
            else assertThat(policies.count()).isEqualTo(1);
        }
        try (var socket = new java.net.ServerSocket(0, 0, InetAddress.getLoopbackAddress())) { port = socket.getLocalPort(); }
        evidence = Path.of("build", "runtime-evidence").toAbsolutePath();
        Files.createDirectories(evidence);
        String vhost = required("DELIVERY_TEST_RABBIT_VHOST");
        if (!vhost.startsWith("harbor-delivery-test-")) throw new IllegalStateException("Dedicated runtime broker vhost required.");
        brokerConnection = new CachingConnectionFactory("127.0.0.1", Integer.parseInt(System.getenv().getOrDefault("DELIVERY_TEST_RABBIT_PORT", "5672")));
        brokerConnection.setUsername(required("DELIVERY_TEST_RABBIT_USERNAME"));
        brokerConnection.setPassword(required("DELIVERY_TEST_RABBIT_PASSWORD"));
        brokerConnection.setVirtualHost(vhost);
        brokerAdmin = new RabbitAdmin(brokerConnection);
        brokerAdmin.declareExchange(new TopicExchange(exchange, true, false));
        brokerAdmin.declareQueue(new org.springframework.amqp.core.Queue(queue, true));
        brokerAdmin.declareBinding(new Binding(queue, Binding.DestinationType.QUEUE, exchange, MessageTypes.DELIVERY_STAGE_CHANGED, null));
        broker = new RabbitTemplate(brokerConnection);
        broker.setReceiveTimeout(5000);
    }

    @AfterAll
    void cleanOwnedBrokerTopology() {
        if (brokerAdmin != null) {
            brokerAdmin.deleteQueue(queue);
            brokerAdmin.deleteExchange(exchange);
        }
        if (brokerConnection != null) brokerConnection.destroy();
    }

    @AfterEach
    void stopOwnedProcess() throws Exception {
        if (process != null) {
            process.destroyForcibly();
            if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Owned test JAR did not stop.");
            process = null;
        }
    }

    @Test
    void actualJarRestartResumesReadyPlanAndPublishesPendingHistory() throws Exception {
        start(false);
        configure(100, null);
        var request = DeliveryIntegrationTest.request();
        put("/internal/v1/deliveries/" + request.getRequestId(), request, DeliveryReceipt.class);
        var ready = new DeliveryControlCommand(UUID.randomUUID(), request.getOrderId(), "TEST", List.of("a", "b"));
        put("/internal/v1/deliveries/" + request.getRequestId() + "/inventory-ready", ready, DeliveryReceipt.class);
        assertThat(receipt(request).getStage()).isEqualTo(DeliveryStage.REQUEST_RECEIVED);
        var before = history(request);
        stopOwnedProcess();
        start(true);
        await(() -> receipt(request).getStage() == DeliveryStage.DELIVERED);
        assertThat(history(request)).extracting(DeliveryStageChanged::getStage).containsExactly(
                DeliveryStage.REQUEST_RECEIVED, DeliveryStage.PICKED_UP, DeliveryStage.IN_TRANSIT, DeliveryStage.DELIVERED);
        assertThat(history(request).get(0).getEventId()).isEqualTo(before.get(0).getEventId());
        for (var event : history(request)) {
            await(() -> "PUBLISHED".equals(get("/internal/v1/publications/" + event.getEventId(), Map.class).get("state")));
        }
        Set<String> receivedIds = new HashSet<>();
        for (int i = 0; i < 20 && receivedIds.size() < 4; i++) {
            var message = broker.receive(queue);
            assertThat(message).isNotNull();
            var json = mapper.readTree(message.getBody());
            if (request.getRequestId().toString().equals(json.path("payload").path("requestId").asText())) {
                receivedIds.add(message.getMessageProperties().getMessageId());
            }
        }
        assertThat(receivedIds).containsAll(history(request).stream().map(e -> e.getEventId().toString()).toList());
        var proof = get("/internal/v1/deliveries/" + request.getRequestId() + "/controls/" + ready.getOperationId(), DeliveryReceipt.class);
        assertThat(proof.getControl().isInventoryReady()).isTrue();
        Files.writeString(evidence.resolve("restart-history.json"), mapper.writeValueAsString(history(request)));
    }

    @Test
    void tombstoneSurvivesActualJarRestartAndRejectsLateAcceptance() throws Exception {
        start(false);
        var request = DeliveryIntegrationTest.request();
        var command = new DeliveryControlCommand(UUID.randomUUID(), request.getOrderId(), "CUSTOMER_CANCEL", List.of());
        var result = put("/internal/v1/deliveries/" + request.getRequestId() + "/abort-if-unaccepted", command, DeliveryReceipt.class);
        assertThat(result.getControl().isRequestFenced()).isTrue();
        stopOwnedProcess();
        start(true);
        assertThat(put("/internal/v1/deliveries/" + request.getRequestId(), request, DeliveryReceipt.class).getStatus()).isEqualTo(OperationStatus.DECLINED);
        assertThat(history(request)).isEmpty();
    }

    @Test
    void actualJarEmitsTerminalLossWithoutLaterDelivery() throws Exception {
        start(true);
        configure(100, DeliveryStage.PICKED_UP);
        var request = DeliveryIntegrationTest.request();
        put("/internal/v1/deliveries/" + request.getRequestId(), request, DeliveryReceipt.class);
        put("/internal/v1/deliveries/" + request.getRequestId() + "/inventory-ready",
                new DeliveryControlCommand(UUID.randomUUID(), request.getOrderId(), "TEST", List.of("a", "b")), DeliveryReceipt.class);
        await(() -> receipt(request).getStage() == DeliveryStage.LOST);
        assertThat(history(request)).extracting(DeliveryStageChanged::getStage)
                .containsExactly(DeliveryStage.REQUEST_RECEIVED, DeliveryStage.PICKED_UP, DeliveryStage.LOST);
        var stop = put("/internal/v1/deliveries/" + request.getRequestId() + "/system-stop",
                new DeliveryControlCommand(UUID.randomUUID(), request.getOrderId(), "LOSS_COMPENSATION", List.of()), DeliveryReceipt.class);
        assertThat(stop.getControl().isPickedUp()).isTrue();
        assertThat(stop.getControl().isSystemStopped()).isTrue();
        Files.writeString(evidence.resolve("loss-history.json"), mapper.writeValueAsString(history(request)));
    }

    private void start(boolean workers) throws Exception {
        Path jar = Path.of(System.getProperty("delivery.jar")).toAbsolutePath();
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                "-Dfile.encoding=UTF-8", "-jar", jar.toString(), "--server.port=" + port,
                "--harbor.messaging.enabled=" + workers, "--harbor.delivery.scheduling-enabled=" + workers,
                "--harbor.delivery.simulation-control-enabled=true", "--harbor.delivery.events-exchange=" + exchange);
        var env = builder.environment();
        env.put("DB_URL", databaseUrl);
        env.put("DB_USERNAME", required("DELIVERY_RUNTIME_DB_USERNAME"));
        env.put("DB_PASSWORD", required("DELIVERY_RUNTIME_DB_PASSWORD"));
        env.put("INTERNAL_SERVICE_TOKEN", token);
        env.put("RABBITMQ_USERNAME", required("DELIVERY_TEST_RABBIT_USERNAME"));
        env.put("RABBITMQ_PASSWORD", required("DELIVERY_TEST_RABBIT_PASSWORD"));
        env.put("RABBITMQ_VIRTUAL_HOST", required("DELIVERY_TEST_RABBIT_VHOST"));
        env.put("RABBITMQ_PORT", System.getenv().getOrDefault("DELIVERY_TEST_RABBIT_PORT", "5672"));
        Path log = evidence.resolve("jar-" + UUID.randomUUID() + ".log");
        builder.redirectErrorStream(true).redirectOutput(log.toFile());
        process = builder.start();
        await(() -> {
            if (!process.isAlive()) throw new IllegalStateException("JAR exited; see runtime-evidence logs.");
            try { return "UP".equals(get("/actuator/health/liveness", Map.class).get("status")); }
            catch (RuntimeException unavailable) { return false; }
        });
    }

    private void configure(long delay, DeliveryStage forced) {
        var current = get("/internal/v1/simulation", Map.class);
        put("/internal/v1/simulation", new PolicyUpdate(UUID.randomUUID(), ((Number) current.get("revision")).longValue(),
                "runtime-test", "isolated actual JAR acceptance", delay, 0, Map.of(), forced), Map.class);
    }

    private DeliveryReceipt receipt(DeliveryRequest request) { return get("/internal/v1/deliveries/" + request.getRequestId(), DeliveryReceipt.class); }

    private List<DeliveryStageChanged> history(DeliveryRequest request) {
        return Arrays.asList(get("/internal/v1/deliveries/" + request.getRequestId() + "/events", DeliveryStageChanged[].class));
    }

    private <T> T get(String path, Class<T> type) { return call(path, null, type); }
    private <T> T put(String path, Object body, Class<T> type) { return call(path, body, type); }

    private <T> T call(String path, Object body, Class<T> type) {
        try {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(4)).header("Authorization", "Bearer " + token);
            if (body == null) request.GET();
            else request.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IllegalStateException("Unexpected HTTP " + response.statusCode() + " at " + path);
            return mapper.readValue(response.body(), type);
        } catch (Exception exception) { throw new IllegalStateException("Runtime HTTP check failed at " + path, exception); }
    }

    private void await(BooleanSupplier condition) throws Exception {
        Instant deadline = Instant.now().plusSeconds(45);
        while (Instant.now().isBefore(deadline)) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        throw new IllegalStateException("Timed out waiting for actual Delivery JAR.");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + name);
        return value;
    }
}
