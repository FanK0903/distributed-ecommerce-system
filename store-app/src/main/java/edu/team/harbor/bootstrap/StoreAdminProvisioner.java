package edu.team.harbor.bootstrap;

import edu.team.harbor.store.StoreApplication;
import edu.team.harbor.store.admin.service.AdminProvisionService;
import org.springframework.boot.builder.SpringApplicationBuilder;

public class StoreAdminProvisioner {
    public static void main(String[] args) throws Exception {
        try(var context=new SpringApplicationBuilder(StoreApplication.class).run(
                "--spring.main.web-application-type=none","--harbor.workflow.enabled=false","--harbor.messaging.enabled=false","--harbor.demo-seed.enabled=false",
                "--spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration,org.springframework.boot.autoconfigure.session.SessionAutoConfiguration",
                "--management.endpoint.health.group.readiness.include=readinessState,db")) {
            context.getBean(AdminProvisionService.class).provision(System.getenv("STORE_ADMIN_CONFIRM"),System.getenv("STORE_ADMIN_USERNAME"),System.getenv("STORE_ADMIN_EMAIL"),System.getenv("STORE_ADMIN_PASSWORD"));
            System.out.println("Administrator account verified/provisioned; existing accounts and passwords were not reset.");
        }
    }
}
