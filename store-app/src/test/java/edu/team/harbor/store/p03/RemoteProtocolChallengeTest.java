package edu.team.harbor.store.p03;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import com.sun.net.httpserver.HttpServer;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.*;
import edu.team.harbor.store.order.integration.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Reuses the P03 loopback-provider pattern, without modifying the production ObjectMapper. */
@Tag("challenge")
class RemoteProtocolChallengeTest {
    HttpServer server;
    ExecutorService workers;
    LocalValidatorFactoryBean validator;
    ObjectMapper mapper;
    IntegrationProperties policy;
    RemoteHttpClient http;
    BankClient bank;
    volatile int status;
    volatile String response, media;
    @BeforeEach void prepare() throws Exception {
        mapper = new ObjectMapper().findAndRegisterModules();
        validator = new LocalValidatorFactoryBean(); validator.afterPropertiesSet();
        policy = new IntegrationProperties(); policy.setServiceToken("challenge-test-only");
        workers = Executors.newFixedThreadPool(2);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); server.setExecutor(workers);
        server.createContext("/", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes(); byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", media); exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            } finally { exchange.close(); }
        });
        server.start(); policy.setBankBaseUrl(URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
        http = new RemoteHttpClient(policy, mapper, new PayloadCodec(mapper, validator)); bank = new BankClient(http, policy);
        status = 200; response = "{}"; media = "application/json";
    }
    @AfterEach void close() { if (server != null) server.stop(0); if (workers != null) workers.shutdownNow(); if (validator != null) validator.close(); }
    TransferCommand command() { return new TransferCommand(UUID.randomUUID(), UUID.randomUUID(), "customer", "store", new Money(new BigDecimal("10.00"), "AUD")); }
    String success(TransferCommand command) throws Exception { return mapper.writeValueAsString(new TransferResult(command.getOperationId(), OperationStatus.SUCCEEDED, "real-response-ref", command.getMoney(), null)); }

    @ParameterizedTest @ValueSource(ints = {400, 401, 403})
    void m12AccessAndInputRejectionsRequireReviewRatherThanBusinessDecline(int code) {
        status = code; assertEquals(RemoteCallException.Kind.CONFIGURATION, assertThrows(RemoteCallException.class, () -> bank.transferFunds(command())).getKind());
    }
    @ParameterizedTest @ValueSource(ints = {429, 500, 502, 503, 504})
    void b03TemporaryTransportErrorsRemainUnknown(int code) {
        status = code; assertEquals(RemoteCallException.Kind.UNKNOWN, assertThrows(RemoteCallException.class, () -> bank.transferFunds(command())).getKind());
    }
    @ParameterizedTest @ValueSource(strings = {"text/html", "text/plain", "application/problem+json"})
    void m14OnlyExactStockErrorMediaCanProveAbsence(String contentType) {
        media = contentType; status = 404;
        response = "{\"errorCode\":\"PRODUCT_NOT_STOCKED\",\"message\":\"Not stocked\",\"timestamp\":\"2026-10-22T00:00:00Z\"}";
        assertEquals(RemoteCallException.Kind.NOT_FOUND, assertThrows(RemoteCallException.class,
                () -> http.queryStock(policy.getBankBaseUrl(), "/stock/test", StockSnapshot.class, value -> {})).getKind());
    }
    @ParameterizedTest @ValueSource(strings = {"duplicate", "trailing", "unknown"})
    void m11AmbiguousSuccessfulPaymentMustNotBecomeTrustedEvidence(String kind) throws Exception {
        var command = command(); String valid = success(command);
        response = switch (kind) {
            case "duplicate" -> "{\"status\":\"DECLINED\"," + valid.substring(1);
            case "trailing" -> valid + " {\"status\":\"DECLINED\"}";
            default -> "{\"unexpected\":true," + valid.substring(1);
        };
        assertEquals(RemoteCallException.Kind.PROTOCOL, assertThrows(RemoteCallException.class, () -> bank.transferFunds(command)).getKind(),
                "An adversarial assertion: do not weaken it to match a permissive parser.");
    }

    @ParameterizedTest @ValueSource(strings = {"amount", "currency"})
    void nestedDuplicateMoneyCannotBecomePaymentEvidence(String field) throws Exception {
        var command = command(); String key = "\"" + field + "\":";
        response = success(command).replace(key, key + (field.equals("amount") ? "0," : "\"USD\","));
        var error = assertThrows(RemoteCallException.class, () -> bank.transferFunds(command));
        assertEquals(RemoteCallException.Kind.PROTOCOL, error.getKind());
        assertEquals("REMOTE_INVALID_RESULT", error.getReasonCode());
    }

    @ParameterizedTest @ValueSource(strings = {"[]", "true", "null", "{"})
    void secondRootOrMalformedTailIsAProtocolError(String tail) throws Exception {
        var command = command(); response = success(command) + " " + tail;
        var error = assertThrows(RemoteCallException.class, () -> bank.transferFunds(command));
        assertEquals(RemoteCallException.Kind.PROTOCOL, error.getKind());
        assertEquals("REMOTE_INVALID_RESULT", error.getReasonCode());
    }

    @Test void validWhitespaceKeepsEvidenceAndSharedMapperUnchanged() throws Exception {
        var command = command(); response = success(command) + " \r\n\t";
        assertFalse(mapper.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        assertFalse(mapper.getFactory().isEnabled(JsonParser.Feature.STRICT_DUPLICATE_DETECTION));
        String before = new PayloadCodec(mapper, validator).fingerprint(command);
        var result = bank.transferFunds(command);
        assertEquals(OperationStatus.SUCCEEDED, result.getStatus());
        assertEquals(command.getOperationId(), result.getOperationId());
        assertEquals(0, command.getMoney().getAmount().compareTo(result.getMoney().getAmount()));
        assertEquals("AUD", result.getMoney().getCurrency()); assertEquals("real-response-ref", result.getTransactionRef());
        assertEquals(before, new PayloadCodec(mapper, validator).fingerprint(command));
        assertFalse(mapper.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        assertFalse(mapper.getFactory().isEnabled(JsonParser.Feature.STRICT_DUPLICATE_DETECTION));
    }

    @Test void bootConfiguredMapperAlsoRejectsAmbiguousEvidenceWithoutGlobalMutation() throws Exception {
        var command = command(); String valid = success(command);
        new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class)).run(context -> {
                    assertNull(context.getStartupFailure());
                    var configured = context.getBean(ObjectMapper.class);
                    var remote = new BankClient(new RemoteHttpClient(policy, configured, new PayloadCodec(configured, validator)), policy);
                    var configuration = configured.getDeserializationConfig(); int parserFeatures = configured.getFactory().getParserFeatures();
                    for (String malformed : List.of("{\"status\":\"DECLINED\"," + valid.substring(1), valid + " {}")) {
                        response = malformed;
                        var error = assertThrows(RemoteCallException.class, () -> remote.transferFunds(command));
                        assertEquals(RemoteCallException.Kind.PROTOCOL, error.getKind());
                        assertEquals("REMOTE_INVALID_RESULT", error.getReasonCode());
                    }
                    response = valid + "\r\n";
                    assertEquals(OperationStatus.SUCCEEDED, remote.transferFunds(command).getStatus());
                    assertSame(configuration, configured.getDeserializationConfig());
                    assertEquals(parserFeatures, configured.getFactory().getParserFeatures());
                });
    }
    @ParameterizedTest @ValueSource(ints = {1048577, 2097152})
    void m13OversizedSuccessfulBodiesAreRejected(int size) {
        response = " ".repeat(size);
        assertEquals(RemoteCallException.Kind.PROTOCOL, assertThrows(RemoteCallException.class, () -> bank.transferFunds(command())).getKind());
    }
    @ParameterizedTest @ValueSource(strings = {"amount", "currency", "identity", "missing-proof"})
    void d07UntrustedSuccessCannotAuthorizeDelivery(String mismatch) throws Exception {
        var command = command(); var result = new TransferResult(command.getOperationId(), OperationStatus.SUCCEEDED, "tx", command.getMoney(), null);
        switch (mismatch) {
            case "amount" -> result.setMoney(new Money(new BigDecimal("10.01"), "AUD"));
            case "currency" -> result.setMoney(new Money(new BigDecimal("10.00"), "USD"));
            case "identity" -> result.setOperationId(UUID.randomUUID());
            case "missing-proof" -> result.setTransactionRef(null);
            default -> throw new AssertionError(mismatch);
        }
        response = mapper.writeValueAsString(result); assertThrows(RemoteCallException.class, () -> bank.transferFunds(command));
    }
}
