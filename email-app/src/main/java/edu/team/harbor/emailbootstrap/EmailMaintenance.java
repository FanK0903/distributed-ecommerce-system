package edu.team.harbor.emailbootstrap;
import edu.team.harbor.email.EmailApplication;
import edu.team.harbor.email.maintenance.service.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import java.sql.DriverManager;
import java.util.UUID;

public final class EmailMaintenance {
    public static void main(String[] args)throws Exception {
        String confirmation=System.getenv("EMAIL_MAINTENANCE_CONFIRM");
        try(var connection=DriverManager.getConnection(System.getenv("DB_URL"),System.getenv("DB_USERNAME"),System.getenv("DB_PASSWORD"))) {
            if(!"harbor_email".equals(confirmation) || !confirmation.equals(connection.getCatalog()))throw new IllegalStateException("Explicit harbor_email maintenance confirmation required.");
        }
        try(var context=new SpringApplicationBuilder(EmailApplication.class).web(WebApplicationType.NONE)
                .run("--harbor.messaging.enabled=false","--harbor.email.sending-enabled=false","--harbor.email.fault.enabled=false",
                        "--spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
                        "--management.endpoint.health.group.readiness.include=readinessState,db")) {
            if ("INSPECT".equals(required("EMAIL_ACTION"))) {
                System.out.println(context.getBean(edu.team.harbor.email.config.PayloadCodec.class).json(context.getBean(EmailDiagnosticsService.class).inspect()));
                return;
            }
            var request=new EmailMaintenanceTransactions.Request(UUID.fromString(required("EMAIL_ACTION_REQUEST_ID")),
                    EmailMaintenanceTransactions.Action.valueOf(required("EMAIL_ACTION")),UUID.fromString(required("EMAIL_ACTION_RESOURCE_ID")),
                    Long.parseLong(required("EMAIL_ACTION_EXPECTED_VERSION")),required("USERNAME"),required("EMAIL_ACTION_REASON"));
            UUID audit=context.getBean(EmailMaintenanceService.class).execute(request);
            System.out.println("Email maintenance queued; auditId="+audit);
        }
    }
    private static String required(String name){String value=System.getenv(name);if(value==null || value.isBlank())throw new IllegalArgumentException("Missing environment: "+name);return value;}
}
