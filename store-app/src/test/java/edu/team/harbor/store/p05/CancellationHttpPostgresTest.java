package edu.team.harbor.store.p05;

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
        "spring.jpa.hibernate.ddl-auto=create-drop", "harbor.demo-seed.enabled=true", "harbor.demo-seed.password=demo-only-test-password", "harbor.workflow.enabled=true", "harbor.normal-orders.enabled=false", "harbor.messaging.enabled=false",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration", "harbor.integration.service-token=p04-contract-test-token",
        "management.endpoint.health.group.readiness.include=readinessState,db"})
class CancellationHttpPostgresTest {
    static final ProtocolFixture fixture;
    static { try { fixture=new ProtocolFixture(); } catch(Exception exception) {throw new ExceptionInInitializerError(exception);} }
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired WarehouseRegistryRepository warehouses;
    @DynamicPropertySource static void config(DynamicPropertyRegistry properties) throws Exception {
        String url=System.getenv("STORE_P05_WEB_TEST_DB_URL");
        if(url==null||!url.startsWith("jdbc:postgresql:")||!"/harbor_store_p05_web_test".equals(URI.create(url.substring(5)).getPath())) throw new IllegalStateException("P05 HTTP verification requires harbor_store_p05_web_test.");
        try(var connection=DriverManager.getConnection(url,System.getenv("STORE_TEST_DB_USERNAME"),System.getenv("STORE_TEST_DB_PASSWORD"))){SessionSchemaInitializer.initialize(connection,"harbor_store_p05_web_test");}
        properties.add("spring.datasource.url",()->url);properties.add("spring.datasource.username",()->System.getenv("STORE_TEST_DB_USERNAME"));properties.add("spring.datasource.password",()->System.getenv("STORE_TEST_DB_PASSWORD"));
        properties.add("harbor.integration.bank-base-url",fixture::url);properties.add("harbor.integration.delivery-base-url",fixture::url);
    }
    @BeforeEach void addresses(){for(var warehouse:warehouses.findAll()){warehouse.setBaseUrl(fixture.url()+(warehouse.getWarehouseId().equals(ProtocolFixture.A)?"/a":"/b"));warehouses.saveAndFlush(warehouse);}}
    @AfterAll static void close(){fixture.close();}

    @Test void customerHttpCancellationEnforcesCsrfOwnershipAndCompletesAutomatically() throws Exception {
        var anonymous=HttpClient.newHttpClient();assertEquals(401,get(anonymous,"/api/v1/orders").statusCode());
        var client=signIn("customer");var session=mapper.readTree(get(client,"/api/v1/session").body());
        var products=mapper.readTree(get(client,"/api/v1/products").body()).path("content");String product=products.get(0).path("id").asText();
        var created=client.send(HttpRequest.newBuilder(uri("/api/v1/orders")).header("Content-Type","application/json").header("Idempotency-Key",UUID.randomUUID().toString())
                .header(session.path("csrfHeader").asText(),session.path("csrfToken").asText())
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of("productId",product,"quantity",2,"recipientEmail","customer@example.test","deliveryAddress","1 University Avenue","city","Sydney","postalCode","2006","countryCode","AU")))).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(202,created.statusCode(),created.body());String id=mapper.readTree(created.body()).path("id").asText();String endpoint="/api/v1/orders/"+id+"/cancellation";
        var noToken=client.send(HttpRequest.newBuilder(uri(endpoint)).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());assertEquals(403,noToken.statusCode());
        var other=signIn("customer2");var otherSession=mapper.readTree(get(other,"/api/v1/session").body());
        var denied=cancel(other,endpoint,otherSession);assertEquals(404,denied.statusCode());
        var before=get(client,"/orders/"+id);assertEquals(200,before.statusCode());assertTrue(before.body().contains("Request cancellation"));
        assertEquals(202,cancel(client,endpoint,session).statusCode());assertEquals(202,cancel(client,endpoint,session).statusCode());
        long deadline=System.nanoTime()+Duration.ofSeconds(30).toNanos();JsonNode order=null;
        do {
            order=mapper.readTree(get(client,"/api/v1/orders/"+id).body());
            if(order.path("progress").path("step").asText().equals("DONE"))assertEquals("CANCELLED",order.path("status").asText(),"Order progress must use one consistent database snapshot.");
            if(order.path("progress").path("cancellation").path("compensationComplete").asBoolean())break;
            Thread.sleep(200);
        }while(System.nanoTime()<deadline);
        assertEquals("CANCELLED",order.path("status").asText(),order.toString());assertEquals("DONE",order.path("progress").path("step").asText());
        assertEquals("NOT_REQUIRED",order.path("progress").path("refund").path("state").asText());assertEquals(2,order.path("progress").path("notifications").size());
        var page=get(client,"/orders/"+id);assertEquals(200,page.statusCode());assertTrue(page.body().contains("Confirmed complete"));assertTrue(page.body().contains("NOT_REQUIRED"));
        assertEquals(0,fixture.transferCalls);assertEquals(0,fixture.deliveryCalls);
    }
    HttpClient signIn(String username)throws Exception {
        var client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        var token=Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(get(client,"/login").body());assertTrue(token.find());
        var response=client.send(HttpRequest.newBuilder(uri("/login")).header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("username="+username+"&password=demo-only-test-password&_csrf="+URLEncoder.encode(token.group(1),StandardCharsets.UTF_8))).build(),HttpResponse.BodyHandlers.ofString());assertEquals(302,response.statusCode());return client;
    }
    HttpResponse<String> cancel(HttpClient client,String path,JsonNode session)throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).header(session.path("csrfHeader").asText(),session.path("csrfToken").asText()).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
    }
    private URI uri(String path){return URI.create("http://127.0.0.1:"+port+path);}
    private HttpResponse<String> get(HttpClient client,String path)throws Exception{return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).GET().build(),HttpResponse.BodyHandlers.ofString());}
}
