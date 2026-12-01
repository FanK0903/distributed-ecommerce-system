package edu.team.harbor.email.e02;
import edu.team.harbor.contracts.*;
import java.time.Instant;
import java.util.*;
class Fixtures {
    static MessageEnvelope<NotificationCommand> command(NotificationType type) {
        UUID order=UUID.randomUUID();return new MessageEnvelope<>(UUID.randomUUID(),MessageTypes.NOTIFICATION_SEND,1,"harbor-store",order.toString(),null,Instant.now(),
            new NotificationCommand(UUID.randomUUID(),order,order+":"+type,"customer@example.test",type,Map.of("subject","Order status","body","Status "+type,"orderId",order.toString())));
    }
    static void database(org.springframework.test.context.DynamicPropertyRegistry p,String variable,String name) {
        String url=System.getenv(variable);
        if(url==null || !url.startsWith("jdbc:postgresql://"))throw new IllegalStateException("Explicit Email test URL required.");
        var uri=java.net.URI.create(url.substring(5));if(!("/"+name).equals(uri.getPath())||uri.getQuery()!=null)throw new IllegalStateException("Dedicated Email test DB required.");
        p.add("spring.datasource.url",()->url);p.add("spring.datasource.username",()->System.getenv("EMAIL_TEST_DB_USERNAME"));p.add("spring.datasource.password",()->System.getenv("EMAIL_TEST_DB_PASSWORD"));
    }
}
