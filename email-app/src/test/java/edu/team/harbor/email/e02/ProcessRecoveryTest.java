package edu.team.harbor.email.e02;

import edu.team.harbor.contracts.*;
import edu.team.harbor.email.config.PayloadCodec;
import edu.team.harbor.email.notification.model.EmailState;
import edu.team.harbor.email.notification.repository.EmailNotificationRepository;
import edu.team.harbor.email.notification.service.NotificationAcceptanceService;
import edu.team.harbor.email.notification.service.EmailFaultInjector.Stage;
import edu.team.harbor.email.messaging.model.OutboxState;
import edu.team.harbor.email.messaging.repository.OutboxMessageRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

@Tag("rabbit") @DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.messaging.enabled=false",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState,db"})
class ProcessRecoveryTest {
    @Autowired NotificationAcceptanceService acceptance;
    @Autowired EmailNotificationRepository notifications;
    @Autowired OutboxMessageRepository outbox;
    @Autowired PayloadCodec codec;
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        Fixtures.database(p, "EMAIL_BROKER_TEST_DB_URL", "harbor_email_broker_test");
    }
    @ParameterizedTest
    @EnumSource(value = Stage.class, names = {"BEFORE_SEND", "AFTER_LOG", "AFTER_SENT_COMMIT", "AFTER_PUBLISH"})
    void executableJarRecoversEachCommittedBoundaryByOriginalIdentity(Stage stage) throws Exception {
        var command = Fixtures.command(NotificationType.DELIVERED);
        acceptance.process("email-process-test", codec.json(command).getBytes(StandardCharsets.UTF_8), command.getMessageId().toString());
        UUID id = command.getPayload().getNotificationId();
        UUID resultId = UUID.nameUUIDFromBytes(("email-result:" + id + ":SENT").getBytes(StandardCharsets.UTF_8));
        String prefix = "harbor.email-e02-process-test." + UUID.randomUUID();
        var factory = new CachingConnectionFactory("127.0.0.1", 5672);
        factory.setUsername(System.getenv("EMAIL_TEST_RABBIT_USERNAME")); factory.setPassword(System.getenv("EMAIL_TEST_RABBIT_PASSWORD"));
        factory.setVirtualHost(System.getenv("EMAIL_TEST_RABBIT_VHOST"));
        var admin = new RabbitAdmin(factory);
        admin.declareExchange(new TopicExchange(prefix + ".events", true, false));
        admin.declareQueue(new org.springframework.amqp.core.Queue(prefix + ".results", true));
        admin.declareBinding(new Binding(prefix + ".results", Binding.DestinationType.QUEUE, prefix + ".events", MessageTypes.NOTIFICATION_RESULT, null));
        Path directory = Path.of("build", "e02-process-evidence", stage.name()); Files.createDirectories(directory);
        Path crashed = directory.resolve("halted.log"), resumed = directory.resolve("resumed.log");
        Process first = null, second = null;
        try {
            first = launch(prefix, stage, stage == Stage.AFTER_PUBLISH ? resultId : id, crashed, true);
            assertTrue(first.waitFor(45, TimeUnit.SECONDS), "Targeted child did not reach its explicit HALT boundary; see " + crashed);
            assertEquals(87, first.exitValue(), "Only the explicitly enabled Email fault should terminate the child");
            second = launch(prefix, stage, id, resumed, false);
            long until = System.nanoTime() + Duration.ofSeconds(45).toNanos();
            boolean complete = false;
            while (System.nanoTime() < until) {
                var sent = notifications.findByNotificationId(id).orElseThrow();
                var result = outbox.findByBusinessKey("email-result:" + id + ":SENT");
                if (sent.getState() == EmailState.SENT && result.isPresent() && result.get().getState() == OutboxState.PUBLISHED) {
                    assertEquals(resultId, result.get().getMessageId()); complete = true; break;
                }
                if (!second.isAlive()) break;
                Thread.sleep(100);
            }
            assertTrue(complete, "Restart must recover the original task and result; see " + resumed);
        } finally {
            stop(first); stop(second);
            for (String q : List.of(prefix + ".main", prefix + ".main.retry", prefix + ".main.dlq", prefix + ".results")) admin.deleteQueue(q);
            for (String e : List.of(prefix + ".events", prefix + ".retry", prefix + ".dead")) admin.deleteExchange(e);
            factory.destroy();
        }
        String marker = "eventType=EMAIL_SIMULATED_SENT notificationId=" + id;
        long logs = Files.readAllLines(crashed).stream().filter(x -> x.contains(marker)).count()
                + Files.readAllLines(resumed).stream().filter(x -> x.contains(marker)).count();
        assertEquals(stage == Stage.AFTER_LOG ? 2 : 1, logs);
        assertEquals(1, outbox.findAll().stream().filter(x -> x.getBusinessKey().equals("email-result:" + id + ":SENT")).count());
    }
    private Process launch(String prefix, Stage stage, UUID target, Path output, boolean fault) throws Exception {
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xms48m", "-Xmx192m", "-jar", System.getProperty("email.test.jar"),
                "--server.port=0", "--harbor.email.queue=" + prefix + ".main", "--harbor.email.events-exchange=" + prefix + ".events",
                "--harbor.email.retry-exchange=" + prefix + ".retry", "--harbor.email.dead-exchange=" + prefix + ".dead",
                "--harbor.messaging.enabled=true", "--harbor.email.sending-enabled=true", "--harbor.email.scheduling-enabled=true",
                "--harbor.email.send.lease-duration=1s", "--harbor.infrastructure.lease-duration=2s", "--harbor.infrastructure.confirm-timeout=500ms",
                "--harbor.email.fault.enabled=" + fault, "--harbor.email.fault.mode=HALT", "--harbor.email.fault.stage=" + stage,
                "--harbor.email.fault.target=" + target, "--harbor.email.fault.confirm-database=harbor_email_broker_test");
        var env = builder.environment(); env.put("DB_URL", System.getenv("EMAIL_BROKER_TEST_DB_URL"));
        env.put("DB_USERNAME", System.getenv("EMAIL_TEST_DB_USERNAME")); env.put("DB_PASSWORD", System.getenv("EMAIL_TEST_DB_PASSWORD"));
        env.put("RABBITMQ_USERNAME", System.getenv("EMAIL_TEST_RABBIT_USERNAME")); env.put("RABBITMQ_PASSWORD", System.getenv("EMAIL_TEST_RABBIT_PASSWORD"));
        env.put("RABBITMQ_VIRTUAL_HOST", System.getenv("EMAIL_TEST_RABBIT_VHOST"));
        return builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
    }
    private void stop(Process process) throws Exception {
        if (process != null && process.isAlive()) { process.destroy(); if (!process.waitFor(5, TimeUnit.SECONDS)) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); } }
    }
}
