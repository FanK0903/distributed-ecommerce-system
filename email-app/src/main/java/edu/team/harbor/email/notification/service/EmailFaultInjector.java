package edu.team.harbor.email.notification.service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit, local-only, one-shot-per-process fault control. No network endpoint. */
@Component
public class EmailFaultInjector {
    public enum Stage { NONE, BEFORE_SEND, AFTER_LOG, AFTER_SENT_COMMIT, AFTER_PUBLISH }
    private final boolean enabled;
    private final Stage stage;
    private final String mode;
    private final UUID target;
    private final AtomicBoolean used = new AtomicBoolean();
    public EmailFaultInjector(@Value("${harbor.email.fault.enabled:false}") boolean enabled,
            @Value("${harbor.email.fault.stage:NONE}") Stage stage,
            @Value("${harbor.email.fault.mode:FAIL}") String mode,
            @Value("${harbor.email.fault.target:}") String target,
            @Value("${harbor.email.fault.confirm-database:}") String confirmation,
            @Value("${spring.datasource.url}") String databaseUrl,
            @Value("${server.address:127.0.0.1}") String address) {
        this.enabled = enabled; this.stage = stage; this.mode = mode;
        this.target = enabled ? UUID.fromString(target) : null;
        if (enabled) {
            var uri = URI.create(databaseUrl.substring(5));
            String database = uri.getPath().substring(1);
            if (!Set.of("127.0.0.1", "localhost", "::1").contains(address) || !Set.of("127.0.0.1", "localhost", "::1").contains(uri.getHost())
                    || !database.equals(confirmation) || !Set.of("harbor_email", "harbor_email_test", "harbor_email_broker_test").contains(database)
                    || uri.getQuery() != null || stage == Stage.NONE || !Set.of("FAIL", "HALT").contains(mode)
                    || (mode.equals("HALT") && database.equals("harbor_email"))) throw new IllegalArgumentException("Explicit loopback Email fault configuration required; HALT is test-only.");
        }
    }
    public void hit(Stage point, UUID identity) {
        if (enabled && stage == point && target.equals(identity) && used.compareAndSet(false, true)) {
            if (mode.equals("HALT")) Runtime.getRuntime().halt(87);
            throw new InjectedFault();
        }
    }
    public static final class InjectedFault extends RuntimeException { public InjectedFault() { super("Explicit local Email fault injected."); } }
}
