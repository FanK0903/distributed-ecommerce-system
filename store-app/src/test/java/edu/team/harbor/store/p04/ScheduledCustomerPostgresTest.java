package edu.team.harbor.store.p04;

import com.fasterxml.jackson.databind.*;
import edu.team.harbor.bootstrap.SessionSchemaInitializer;
import edu.team.harbor.store.order.repository.WarehouseRegistryRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

@Tag("postgres")
@ActiveProfiles("contract-test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.demo-seed.enabled=true", "harbor.demo-seed.password=demo-only-test-password", "harbor.workflow.enabled=true", "harbor.messaging.enabled=false",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration", "harbor.integration.service-token=p04-contract-test-token",
        "management.endpoint.health.group.readiness.include=readinessState,db"})
class ScheduledCustomerPostgresTest {
    static final ProtocolFixture fixture;
    static { try { fixture=new ProtocolFixture(); } catch(Exception exception) {throw new ExceptionInInitializerError(exception);} }
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired WarehouseRegistryRepository warehouses;
    @DynamicPropertySource static void config(DynamicPropertyRegistry properties) throws Exception {
        String url=System.getenv("STORE_P04_WEB_TEST_DB_URL");
        if(url==null||!url.startsWith("jdbc:postgresql:")||!"/harbor_store_p04_web_test".equals(URI.create(url.substring(5)).getPath())) throw new IllegalStateException("Scheduled P04 HTTP verification requires harbor_store_p04_web_test.");
        try(var connection=DriverManager.getConnection(url,System.getenv("STORE_TEST_DB_USERNAME"),System.getenv("STORE_TEST_DB_PASSWORD"))){SessionSchemaInitializer.initialize(connection,"harbor_store_p04_web_test");}
        properties.add("spring.datasource.url",()->url);properties.add("spring.datasource.username",()->System.getenv("STORE_TEST_DB_USERNAME"));properties.add("spring.datasource.password",()->System.getenv("STORE_TEST_DB_PASSWORD"));
        properties.add("harbor.integration.bank-base-url",fixture::url);properties.add("harbor.integration.delivery-base-url",fixture::url);
    }
    @BeforeEach void addresses(){for(var warehouse:warehouses.findAll()){warehouse.setBaseUrl(fixture.url()+(warehouse.getWarehouseId().equals(ProtocolFixture.A)?"/a":"/b"));warehouses.saveAndFlush(warehouse);}}
    @AfterAll static void close(){fixture.close();}
    @Test void authenticatedHttpOrderRunsAutomaticallyToDelivered() throws Exception {
        var client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        var login=get(client,"/login");var match=Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(login.body());assertTrue(match.find());
        var signedIn=client.send(HttpRequest.newBuilder(uri("/login")).header("Content-Type","application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("username=customer&password=demo-only-test-password&_csrf="+URLEncoder.encode(match.group(1),StandardCharsets.UTF_8))).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(302,signedIn.statusCode());
        var session=mapper.readTree(get(client,"/api/v1/session").body());
        var products=mapper.readTree(get(client,"/api/v1/products").body()).path("content");String product=null;for(var candidate:products)if(candidate.path("sku").asText().equals("HARBOR-MUG"))product=candidate.path("id").asText();assertNotNull(product);
        String key=UUID.randomUUID().toString();String body=mapper.writeValueAsString(Map.of("productId",product,"quantity",9,"recipientEmail","customer@example.test","deliveryAddress","1 University Avenue","city","Sydney","postalCode","2006","countryCode","AU"));
        var post=HttpRequest.newBuilder(uri("/api/v1/orders")).header("Content-Type","application/json").header("Idempotency-Key",key).header(session.path("csrfHeader").asText(),session.path("csrfToken").asText()).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var accepted=client.send(post,HttpResponse.BodyHandlers.ofString());assertEquals(202,accepted.statusCode(),accepted.body());String id=mapper.readTree(accepted.body()).path("id").asText();
        long deadline=System.nanoTime()+Duration.ofSeconds(60).toNanos();JsonNode order=null;
        do{order=mapper.readTree(get(client,"/api/v1/orders/"+id).body());if(order.path("status").asText().equals("COMPLETED"))break;Thread.sleep(200);}while(System.nanoTime()<deadline);
        assertEquals("COMPLETED",order.path("status").asText(),order.toString());assertTrue(order.path("progress").path("inventoryReady").asBoolean());
        assertEquals(2,order.path("progress").path("allocations").size());assertEquals(4,order.path("progress").path("events").size());assertEquals(3,order.path("progress").path("notifications").size());
        var page=get(client,"/orders/"+id);assertEquals(200,page.statusCode());assertTrue(page.body().contains("Delivered."));
        var replay=client.send(post,HttpResponse.BodyHandlers.ofString());assertEquals(202,replay.statusCode());assertEquals(id,mapper.readTree(replay.body()).path("id").asText());
        assertEquals(1,fixture.transferCalls);assertEquals(1,fixture.deliveryCalls);assertEquals(2,fixture.commitCalls);assertEquals(1,fixture.readyCalls);
    }
    private URI uri(String path){return URI.create("http://127.0.0.1:"+port+path);}
    private HttpResponse<String> get(HttpClient client,String path)throws Exception{return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).GET().build(),HttpResponse.BodyHandlers.ofString());}
}
