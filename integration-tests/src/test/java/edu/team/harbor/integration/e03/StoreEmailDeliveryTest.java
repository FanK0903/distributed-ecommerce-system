package edu.team.harbor.integration.e03;

import com.fasterxml.jackson.databind.*;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.StoreApplication;
import edu.team.harbor.email.EmailApplication;
import edu.team.harbor.store.notification.repository.NotificationRecordRepository;
import edu.team.harbor.store.notification.service.NotificationService;
import edu.team.harbor.store.messaging.repository.OutboxMessageRepository;
import edu.team.harbor.store.messaging.model.OutboxState;
import edu.team.harbor.email.notification.repository.EmailNotificationRepository;
import edu.team.harbor.email.notification.model.EmailState;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

@Tag("delivery") @TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class StoreEmailDeliveryTest {
    final String vhost = "harbor.email-e03-test." + UUID.randomUUID();
    final Path evidence = Path.of("build", "delivery-evidence", vhost);
    ConfigurableApplicationContext storeFixture, emailFixture;
    Process storeProcess, emailProcess;
    Path storeLog, emailLog;
    final List<Path> emailLogs = new ArrayList<>();
    ConnectionProxy brokerLink, emailDatabaseLink;
    CachingConnectionFactory connection;
    RabbitAdmin admin;
    RabbitTemplate rabbit;
    ObjectMapper mapper;
    int storePort, emailPort, launches;
    HttpClient customer;
    final List<Ref> refs = new ArrayList<>();
    final List<Map<String,Object>> facts = new ArrayList<>();
    boolean vhostCreated;
    record Ref(UUID orderId, UUID notificationId, UUID messageId, NotificationType type) { }

    @BeforeAll void prepare() throws Exception {
        Files.createDirectories(evidence);
        guard("DELIVERY_STORE_DB_URL", "harbor_store_email_e03_test");
        guard("DELIVERY_EMAIL_DB_URL", "harbor_email_e03_test");
        storeFixture = fixture(StoreApplication.class, env("DELIVERY_STORE_DB_URL"), "STORE_TEST_DB", true);
        try (var c = DriverManager.getConnection(env("DELIVERY_STORE_DB_URL"), env("STORE_TEST_DB_USERNAME"), env("STORE_TEST_DB_PASSWORD"))) {
            edu.team.harbor.bootstrap.SessionSchemaInitializer.initialize(c, "harbor_store_email_e03_test");
        }
        emailFixture = fixture(EmailApplication.class, env("DELIVERY_EMAIL_DB_URL"), "EMAIL_TEST_DB", false);
        mapper = storeFixture.getBean(ObjectMapper.class);
        docker("add_vhost", vhost); vhostCreated = true; docker("set_permissions", "-p", vhost, env("EMAIL_TEST_RABBIT_USERNAME"), ".*", ".*", ".*");
        connection = new CachingConnectionFactory("127.0.0.1", 5672);
        connection.setUsername(env("EMAIL_TEST_RABBIT_USERNAME")); connection.setPassword(env("EMAIL_TEST_RABBIT_PASSWORD")); connection.setVirtualHost(vhost);
        admin = new RabbitAdmin(connection); rabbit = new RabbitTemplate(connection);
        brokerLink = new ConnectionProxy(5672); emailDatabaseLink = new ConnectionProxy(5433);
        storePort = freePort(); emailPort = freePort();
        startStore();
    }
    ConfigurableApplicationContext fixture(Class<?> app, String url, String prefix, boolean store) {
        return new SpringApplicationBuilder(app).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=" + url, "--spring.datasource.username=" + env(prefix + "_USERNAME"), "--spring.datasource.password=" + env(prefix + "_PASSWORD"),
                "--spring.jpa.hibernate.ddl-auto=create-drop", "--harbor.messaging.enabled=false", "--harbor.workflow.enabled=false", "--harbor.normal-orders.enabled=false", "--harbor.demo-seed.enabled=" + store, "--harbor.demo-seed.password=demo-only-test-password",
                "--harbor.email.sending-enabled=false", "--harbor.email.fault.enabled=false",
                "--spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration,org.springframework.boot.autoconfigure.session.SessionAutoConfiguration",
                "--management.endpoint.health.group.readiness.include=readinessState,db");
    }
    @Test @Order(1) void absentEmailQueueRetainsStoreOutboxThenRecovers() throws Exception {
        assertNull(admin.getQueueInfo("harbor.email.send.v1"));
        Ref ref = enqueue(NotificationType.PICKED_UP);
        await(() -> storeOutbox(ref).getLastErrorCode() != null, 20, "Store must observe mandatory return before Email declares its queue");
        assertNotEquals(OutboxState.PUBLISHED, storeOutbox(ref).getState()); assertEquals(NotificationStatus.PENDING, status(ref));
        login(); assertStoreAvailable(ref);
        startEmail(); sent(ref);
        record("01-no-email-queue", List.of(ref), Map.of("unroutableObserved", true, "emailDeclaredOwnQueue", true));
    }
    @Test @Order(2) void bothExecutableJarsDeliverAllEightNotificationTypes() throws Exception {
        var batch = new ArrayList<Ref>();
        for (var type : NotificationType.values()) batch.add(enqueue(type));
        for (var ref : batch) { sent(ref); assertEquals(1, emailRows().findByNotificationId(ref.notificationId()).orElseThrow().getAttempts()); }
        assertStoreAvailable(batch.get(0));
        record("02-all-eight-types", batch, Map.of("types", Arrays.stream(NotificationType.values()).map(Enum::name).toList(), "actualStoreOutboxAndBothConsumers", true));
    }
    @Test @Order(3) void declaredQueueRetainsCommandsWhileEmailProcessIsStopped() throws Exception {
        stop(emailProcess); emailProcess = null;
        await(() -> info("harbor.email.send.v1").getConsumerCount() == 0, 10, "Email consumer stopped");
        var batch = List.of(enqueue(NotificationType.PICKED_UP), enqueue(NotificationType.IN_TRANSIT), enqueue(NotificationType.DELIVERED));
        await(() -> info("harbor.email.send.v1").getMessageCount() >= 3, 20, "Three commands must accumulate durably");
        for (var ref : batch) { assertEquals(NotificationStatus.PENDING, status(ref)); assertStoreAvailable(ref); }
        startEmail(); for (var ref : batch) sent(ref);
        record("03-email-process-offline", batch, Map.of("durableBacklogObserved", 3, "storeStayedAvailable", true, "fullDeliveryWorkflowExecuted", false));
    }
    @Test @Order(4) void duplicateConflictPoisonAndAuditedReplayUseNormalPipeline() throws Exception {
        Ref ref = refs.get(0); var original = storeOutbox(ref);
        publish(MessageTypes.NOTIFICATION_SEND, Base64.getDecoder().decode(original.getBodyBase64()), original.getMessageId());
        var result = emailFixture.getBean(edu.team.harbor.email.messaging.repository.OutboxMessageRepository.class).findByBusinessKey("email-result:" + ref.notificationId() + ":SENT").orElseThrow();
        publish(MessageTypes.NOTIFICATION_RESULT, Base64.getDecoder().decode(result.getBodyBase64()), result.getMessageId());
        var changed = mapper.readTree(Base64.getDecoder().decode(original.getBodyBase64()));
        UUID conflictId = UUID.randomUUID(); ((com.fasterxml.jackson.databind.node.ObjectNode) changed).put("messageId", conflictId.toString());
        ((com.fasterxml.jackson.databind.node.ObjectNode) changed.path("payload")).put("recipient", "other@example.test");
        publish(MessageTypes.NOTIFICATION_SEND, mapper.writeValueAsBytes(changed), conflictId);
        UUID poison = UUID.randomUUID(); publish(MessageTypes.NOTIFICATION_SEND, "{".getBytes(StandardCharsets.UTF_8), poison);
        var failures = emailFixture.getBean(edu.team.harbor.email.messaging.repository.MessageFailureRepository.class);
        await(() -> failures.findAll().stream().anyMatch(f -> f.getMessageId().equals(poison)) && failures.findAll().stream().anyMatch(f -> f.getMessageId().equals(conflictId)), 20, "Both bad messages must be recorded");
        var bad = failures.findAll().stream().filter(f -> f.getMessageId().equals(poison)).findFirst().orElseThrow();
        emailFixture.getBean(edu.team.harbor.email.maintenance.service.EmailMaintenanceService.class).execute(
                new edu.team.harbor.email.maintenance.service.EmailMaintenanceTransactions.Request(UUID.randomUUID(), edu.team.harbor.email.maintenance.service.EmailMaintenanceTransactions.Action.REPLAY_FAILURE,
                        bad.getId(), bad.getVersion(), "e03-local-operator", "Verify original poison remains rejected"));
        await(() -> failures.findById(bad.getId()).orElseThrow().getState() == edu.team.harbor.email.messaging.model.FailureState.DEAD_LETTER, 20, "Original poison must fail validation again");
        assertEquals(1, emailRows().findByNotificationId(ref.notificationId()).orElseThrow().getAttempts()); assertEquals(NotificationStatus.SENT, status(ref));
        assertEquals("customer@example.test", emailRows().findByNotificationId(ref.notificationId()).orElseThrow().getRecipient());
        assertEquals(1, emailFixture.getBean(edu.team.harbor.email.maintenance.repository.EmailMaintenanceActionRepository.class).count());
        record("04-duplicate-conflict-poison-replay", List.of(ref), Map.of("auditedReplay", true, "invalidOriginalStillDead", true, "identityPreserved", true));
    }
    @Test @Order(5) void ambiguousJsonIsDeadLetteredWithoutInboxEffectsAndHealthyMessagesStillFlow() throws Exception {
        Ref ref = enqueue(NotificationType.PICKED_UP); sent(ref);
        var result = emailFixture.getBean(edu.team.harbor.email.messaging.repository.OutboxMessageRepository.class)
                .findByBusinessKey("email-result:" + ref.notificationId() + ":SENT").orElseThrow();
        for (boolean command : List.of(true, false)) {
            byte[] valid = Base64.getDecoder().decode(command ? storeOutbox(ref).getBodyBase64() : result.getBodyBase64());
            String queue = command ? "harbor.email.send.v1" : "harbor.store.notification-result.v1";
            for (String corruption : List.of("duplicate", "trailing")) {
                UUID id = UUID.randomUUID(); var tree = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(valid);
                tree.put("messageId", id.toString()); String json = mapper.writeValueAsString(tree);
                byte[] body = (corruption.equals("duplicate") ? "{\"schemaVersion\":2," + json.substring(1) : json + " {}").getBytes(StandardCharsets.UTF_8);
                publish(command ? MessageTypes.NOTIFICATION_SEND : MessageTypes.NOTIFICATION_RESULT, body, id);
                if (command) {
                    var failures = emailFixture.getBean(edu.team.harbor.email.messaging.repository.MessageFailureRepository.class);
                    await(() -> failures.findAll().stream().anyMatch(f -> f.getMessageId().equals(id)
                            && f.getState() == edu.team.harbor.email.messaging.model.FailureState.DEAD_LETTER), 20, "Email must isolate ambiguous JSON");
                    assertEquals("INVALID_MESSAGE_CONTRACT", failures.findAll().stream().filter(f -> f.getMessageId().equals(id)).findFirst().orElseThrow().getLastErrorCode());
                    assertTrue(emailFixture.getBean(edu.team.harbor.email.messaging.repository.InboxMessageRepository.class).findAll().stream().noneMatch(m -> m.getMessageId().equals(id)));
                } else {
                    var failures = storeFixture.getBean(edu.team.harbor.store.messaging.repository.MessageFailureRepository.class);
                    await(() -> failures.findAll().stream().anyMatch(f -> f.getMessageId().equals(id)
                            && f.getState() == edu.team.harbor.store.messaging.model.FailureState.DEAD_LETTER), 20, "Store must isolate ambiguous JSON");
                    assertEquals("INVALID_MESSAGE_CONTRACT", failures.findAll().stream().filter(f -> f.getMessageId().equals(id)).findFirst().orElseThrow().getLastErrorCode());
                    assertTrue(storeFixture.getBean(edu.team.harbor.store.messaging.repository.InboxMessageRepository.class).findAll().stream().noneMatch(m -> m.getMessageId().equals(id)));
                }
                final Message[] dead = new Message[1];
                await(() -> { var message = rabbit.receive(queue + ".dlq"); if (message != null && id.toString().equals(message.getMessageProperties().getMessageId())) dead[0] = message; return dead[0] != null; }, 20, "Original ambiguous body must reach DLQ");
                assertArrayEquals(body, dead[0].getBody());
            }
        }
        assertEquals(NotificationStatus.SENT, storeFixture.getBean(NotificationRecordRepository.class).findByNotificationId(ref.notificationId()).orElseThrow().getStatus());
        assertEquals(1, emailRows().findByNotificationId(ref.notificationId()).orElseThrow().getAttempts());
        Ref healthy = enqueue(NotificationType.IN_TRANSIT); sent(healthy);
        record("05-strict-json-isolation", List.of(ref, healthy), Map.of("ambiguousMessagesDeadLettered", 4, "noPoisonInbox", true, "healthyFollowingMessageSent", true));
    }
    @Test @Order(5) void brokerLinkPartitionPreservesIntentsAndRecovers() throws Exception {
        brokerLink.enabled(false);
        Ref ref;
        try {
            ref = enqueue(NotificationType.REFUND_PENDING); Thread.sleep(1600);
            assertEquals(NotificationStatus.PENDING, status(ref)); assertStoreAvailable(ref);
        } finally { brokerLink.enabled(true); }
        sent(ref);
        record("05-broker-link-partition", List.of(ref), Map.of("sharedBrokerNotStopped", true, "applicationConnectionsInterrupted", true));
    }
    @Test @Order(6) void briefEmailDatabaseLinkFailureDoesNotAcknowledgeAwayWork() throws Exception {
        emailDatabaseLink.enabled(false);
        Ref ref;
        try {
            ref = enqueue(NotificationType.REFUND_SUCCEEDED); Thread.sleep(1200);
            assertEquals(NotificationStatus.PENDING, status(ref)); assertStoreAvailable(ref);
        } finally { emailDatabaseLink.enabled(true); }
        sent(ref);
        record("06-email-database-link-partition", List.of(ref), Map.of("emailDatabaseConnectionInterrupted", true, "sharedPostgresNotStopped", true));
    }
    @Test @Order(7) void storeProcessRestartPreservesSessionAndResumesOriginalOutbox() throws Exception {
        stop(storeProcess); storeProcess = null;
        Ref ref = enqueue(NotificationType.REFUND_NOT_REQUIRED);
        assertEquals(NotificationStatus.PENDING, status(ref));
        startStore(); sent(ref); assertStoreAvailable(ref);
        record("07-store-process-restart", List.of(ref), Map.of("jdbcSessionSurvived", true, "originalIntentResumed", true));
    }
    @Test @Order(8) void finalRowsAndSimulatedLogsRetainOneLogicalNotification() throws Exception {
        for (var ref : refs) {
            sent(ref);
            assertEquals(1, emailRows().findAll().stream().filter(n -> n.getNotificationId().equals(ref.notificationId())).count());
            String marker = "eventType=EMAIL_SIMULATED_SENT notificationId=" + ref.notificationId(); long logs = 0;
            for (Path log : emailLogs) logs += Files.readAllLines(log).stream().filter(line -> line.contains(marker)).count();
            assertEquals(1, logs, "This acceptance run crashes only idle processes; E02 separately covers duplicate-log boundary");
        }
        assertEquals(5, tables(env("DELIVERY_EMAIL_DB_URL"), "EMAIL_TEST_DB"));
        assertEquals(24, tables(env("DELIVERY_STORE_DB_URL"), "STORE_TEST_DB"));
        record("08-final-consistency", refs, Map.of("emailSchemaTables", 5, "storeSchemaIncludingSession", 24, "realFulfilmentExecuted", false));
    }
    Ref enqueue(NotificationType type) {
        var user = storeFixture.getBean(edu.team.harbor.store.auth.repository.UserAccountRepository.class).findByUsername("customer").orElseThrow();
        var product = storeFixture.getBean(edu.team.harbor.store.catalog.repository.ProductRepository.class).findBySku("HARBOR-MUG").orElseThrow();
        UUID order = storeFixture.getBean(edu.team.harbor.store.order.service.OrderApplicationService.class).create(user.getId(), UUID.randomUUID().toString(),
                new edu.team.harbor.store.order.dto.CreateOrderRequest(product.getId(), 1, "customer@example.test", "Campus"), "email-e03-test").id();
        UUID notification = UUID.randomUUID();
        storeFixture.getBean(NotificationService.class).enqueueNotification(new NotificationCommand(notification, order, order + ":" + type, "customer@example.test", type, Map.of("subject", "Harbor E03 order", "body", "Notification " + type)));
        var row = storeFixture.getBean(OutboxMessageRepository.class).findByBusinessKey("notification:" + notification).orElseThrow();
        var ref = new Ref(order, notification, row.getMessageId(), type); refs.add(ref); return ref;
    }
    NotificationStatus status(Ref ref) { return storeFixture.getBean(NotificationRecordRepository.class).findByNotificationId(ref.notificationId()).orElseThrow().getStatus(); }
    edu.team.harbor.store.messaging.model.OutboxMessage storeOutbox(Ref ref) { return storeFixture.getBean(OutboxMessageRepository.class).findByBusinessKey("notification:" + ref.notificationId()).orElseThrow(); }
    EmailNotificationRepository emailRows() { return emailFixture.getBean(EmailNotificationRepository.class); }
    void sent(Ref ref) throws Exception {
        await(() -> status(ref) == NotificationStatus.SENT, 70, "Original Store notification must receive SENT: " + ref.notificationId());
        assertEquals(EmailState.SENT, emailRows().findByNotificationId(ref.notificationId()).orElseThrow().getState());
        assertEquals(OutboxState.PUBLISHED, storeOutbox(ref).getState());
    }
    void startStore() throws Exception { storeLog = evidence.resolve("store-" + (++launches) + ".log"); storeProcess = launch(true, storeLog); ready(storeProcess, storePort, storeLog); }
    void startEmail() throws Exception { emailLog = evidence.resolve("email-" + (++launches) + ".log"); emailLogs.add(emailLog); emailProcess = launch(false, emailLog); ready(emailProcess, emailPort, emailLog); }
    Process launch(boolean store, Path log) throws Exception {
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8", "-Xms48m", "-Xmx224m", "-jar",
                System.getProperty(store ? "delivery.store.jar" : "delivery.email.jar"), "--server.address=127.0.0.1", "--server.port=" + (store ? storePort : emailPort),
                "--spring.jpa.hibernate.ddl-auto=validate", "--harbor.workflow.enabled=false", "--harbor.normal-orders.enabled=false", "--harbor.demo-seed.enabled=false", "--harbor.messaging.enabled=true",
                "--harbor.email.sending-enabled=true", "--harbor.email.fault.enabled=false", "--harbor.infrastructure.max-attempts=20",
                "--spring.rabbitmq.requested-heartbeat=2s", "--spring.rabbitmq.connection-timeout=1s", "--spring.datasource.hikari.connection-timeout=1000",
                "--spring.datasource.hikari.validation-timeout=500", "--harbor.messaging.poll-delay-ms=300"));
        var builder = new ProcessBuilder(args); var environment = builder.environment();
        environment.put("DB_URL", store ? env("DELIVERY_STORE_DB_URL") : "jdbc:postgresql://127.0.0.1:" + emailDatabaseLink.port() + "/harbor_email_e03_test");
        environment.put("DB_USERNAME", env(store ? "STORE_TEST_DB_USERNAME" : "EMAIL_TEST_DB_USERNAME")); environment.put("DB_PASSWORD", env(store ? "STORE_TEST_DB_PASSWORD" : "EMAIL_TEST_DB_PASSWORD"));
        environment.put("RABBITMQ_HOST", "127.0.0.1"); environment.put("RABBITMQ_PORT", Integer.toString(brokerLink.port()));
        environment.put("RABBITMQ_USERNAME", env("EMAIL_TEST_RABBIT_USERNAME")); environment.put("RABBITMQ_PASSWORD", env("EMAIL_TEST_RABBIT_PASSWORD")); environment.put("RABBITMQ_VIRTUAL_HOST", vhost);
        return builder.redirectErrorStream(true).redirectOutput(log.toFile()).start();
    }
    void ready(Process process, int port, Path log) throws Exception {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        await(() -> {
            if (!process.isAlive()) throw new AssertionError("Application exited; see " + log);
            try { return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health/readiness")).timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 200; }
            catch (Exception unavailable) { return false; }
        }, 75, "Actual JAR readiness: " + log);
    }
    void login() throws Exception {
        customer = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(3)).build();
        var form = get("/login").body(); var matcher = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(form); assertTrue(matcher.find());
        var response = customer.send(HttpRequest.newBuilder(uri("/login")).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("username=customer&password=demo-only-test-password&_csrf=" + URLEncoder.encode(matcher.group(1), StandardCharsets.UTF_8))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(302, response.statusCode());
    }
    void assertStoreAvailable(Ref ref) throws Exception { assertEquals(200, get("/products").statusCode()); assertEquals(200, get("/api/v1/orders/" + ref.orderId()).statusCode()); assertEquals(edu.team.harbor.store.order.model.OrderStatus.PROCESSING, storeFixture.getBean(edu.team.harbor.store.order.repository.StoreOrderRepository.class).findById(ref.orderId()).orElseThrow().getStatus()); }
    HttpResponse<String> get(String path) throws Exception { return customer.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString()); }
    URI uri(String path) { return URI.create("http://127.0.0.1:" + storePort + path); }
    QueueInformation info(String name) { return Objects.requireNonNull(admin.getQueueInfo(name)); }
    void publish(String route, byte[] body, UUID id) { var p = new MessageProperties(); p.setMessageId(id.toString()); p.setContentType("application/json"); p.setDeliveryMode(MessageDeliveryMode.PERSISTENT); rabbit.send(MessageTypes.EVENTS_EXCHANGE, route, new Message(body, p)); }
    void record(String name, List<Ref> batch, Map<String,Object> extra) throws Exception {
        var item = new LinkedHashMap<String,Object>(); item.put("scenario", name); item.put("at", Instant.now().toString()); item.put("facts", extra);
        item.put("notifications", batch.stream().map(ref -> {
            var result = emailFixture.getBean(edu.team.harbor.email.messaging.repository.OutboxMessageRepository.class)
                    .findByBusinessKey("email-result:" + ref.notificationId() + ":SENT").orElseThrow();
            return Map.of("orderId", ref.orderId().toString(), "notificationId", ref.notificationId().toString(),
                    "commandMessageId", ref.messageId().toString(), "resultMessageId", result.getMessageId().toString(),
                    "commandSha256", edu.team.harbor.store.config.PayloadFingerprint.sha256(Base64.getDecoder().decode(storeOutbox(ref).getBodyBase64())),
                    "type", ref.type().name(), "storeStatus", status(ref).name());
        }).toList());
        facts.add(item); Files.writeString(evidence.resolve(name + ".json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(item));
    }
    static int tables(String url, String prefix) throws Exception { try (var c = DriverManager.getConnection(url, env(prefix + "_USERNAME"), env(prefix + "_PASSWORD")); var rows = c.getMetaData().getTables(c.getCatalog(), "public", "%", new String[]{"TABLE"})) { int count = 0; while (rows.next()) count++; return count; } }
    static void await(BooleanSupplier condition, int seconds, String explanation) throws Exception { long until = System.nanoTime() + Duration.ofSeconds(seconds).toNanos(); do { if (condition.getAsBoolean()) return; Thread.sleep(150); } while (System.nanoTime() < until); fail(explanation); }
    static void guard(String variable, String name) { var url = env(variable); if (!url.startsWith("jdbc:postgresql://")) throw new IllegalStateException("Dedicated delivery test URL required."); var uri = URI.create(url.substring(5)); if (!("/" + name).equals(uri.getPath()) || uri.getQuery() != null || !"127.0.0.1".equals(uri.getHost()) || uri.getPort() != 5433) throw new IllegalStateException("Only the fixed local delivery test database is allowed."); }
    static String env(String name) { var value = System.getenv(name); if (value == null || value.isBlank()) throw new IllegalStateException("Missing explicit test environment: " + name); return value; }
    static int freePort() throws Exception { try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { return socket.getLocalPort(); } }
    static void stop(Process process) throws Exception { if (process != null && process.isAlive()) { process.destroy(); if (!process.waitFor(5, TimeUnit.SECONDS)) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); } } }
    static void docker(String... values) throws Exception { var args = new ArrayList<>(List.of("docker", "exec", "harbor-rabbitmq", "rabbitmqctl")); args.addAll(List.of(values)); var process = new ProcessBuilder(args).redirectErrorStream(true).start(); process.getInputStream().transferTo(java.io.OutputStream.nullOutputStream()); if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) throw new IllegalStateException("Isolated test vhost operation failed."); }
    @AfterAll void cleanup() throws Exception {
        stop(emailProcess); stop(storeProcess);
        if (brokerLink != null) brokerLink.close(); if (emailDatabaseLink != null) emailDatabaseLink.close(); if (connection != null) connection.destroy();
        if (vhostCreated && vhost.startsWith("harbor.email-e03-test.")) docker("delete_vhost", vhost);
        if (emailFixture != null) emailFixture.close(); if (storeFixture != null) storeFixture.close();
        if (mapper != null) Files.writeString(evidence.resolve("summary.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("scenariosRecorded", facts.size(), "notifications", refs.size(), "ownedProcessesStopped", true, "isolatedVhostDeleted", true, "completeBusinessOrderOrS2Passed", false)));
    }
}
