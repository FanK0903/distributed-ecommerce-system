package edu.team.harbor.store.order.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import edu.team.harbor.store.config.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.net.URI;
import java.net.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

@Component
public class RemoteHttpClient {
    private final IntegrationProperties properties;
    private final ObjectMapper mapper;
    private final PayloadCodec codec;
    private final HttpClient client;
    public RemoteHttpClient(IntegrationProperties properties, ObjectMapper mapper, PayloadCodec codec) {
        this.properties = properties; this.mapper = mapper; this.codec = codec;
        this.client = HttpClient.newBuilder().connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    }
    public <T> T call(URI base, String path, Object command, Class<T> type, Consumer<T> identityCheck) {
        return call(base, path, command, mapper.constructType(type), identityCheck);
    }
    public <T> T call(URI base, String path, Object command, com.fasterxml.jackson.databind.JavaType type, Consumer<T> identityCheck) {
        return call(base, path, command, type, identityCheck, false);
    }
    public <T> T queryStock(URI base, String path, Class<T> type, Consumer<T> identityCheck) {
        return call(base, path, null, mapper.constructType(type), identityCheck, true);
    }
    private <T> T call(URI base, String path, Object command, com.fasterxml.jackson.databind.JavaType type,
            Consumer<T> identityCheck, boolean stockQuery) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Remote calls must be outside DB transactions.");
        String token = properties.getServiceToken();
        if (token == null || token.isBlank()) throw failure(RemoteCallException.Kind.CONFIGURATION, "SERVICE_TOKEN_MISSING");
        if (command != null) codec.validate(command);
        String url = base.toString().replaceAll("/$", "") + path;
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(properties.getReadTimeout())
                .header("Accept", "application/json").header("Authorization", "Bearer " + token);
        String correlation = org.slf4j.MDC.get(CorrelationIdFilter.ATTRIBUTE);
        if (correlation != null && correlation.matches("[A-Za-z0-9._-]{1,64}")) builder.header(CorrelationIdFilter.HEADER, correlation);
        if (command == null) builder.GET();
        else builder.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(codec.json(command), StandardCharsets.UTF_8));
        try {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            if (response.body().length > 1048576) throw failure(RemoteCallException.Kind.PROTOCOL, "REMOTE_BODY_TOO_LARGE");
            if (status == 404) {
                if (stockQuery && productNotStocked(response)) {
                    throw failure(RemoteCallException.Kind.PRODUCT_NOT_STOCKED, "PRODUCT_NOT_STOCKED");
                }
                throw failure(RemoteCallException.Kind.NOT_FOUND, "REMOTE_NOT_FOUND");
            }
            if (status == 400 || status == 401 || status == 403) throw failure(RemoteCallException.Kind.CONFIGURATION, "REMOTE_ACCESS_OR_INPUT_REJECTED");
            if (status >= 500 || status == 429) throw failure(RemoteCallException.Kind.UNKNOWN, "REMOTE_UNAVAILABLE");
            if ((status < 200 || status >= 300) && status != 409) throw failure(RemoteCallException.Kind.PROTOCOL, "REMOTE_HTTP_PROTOCOL");
            if (response.body().length > 1048576) throw failure(RemoteCallException.Kind.PROTOCOL, "REMOTE_BODY_TOO_LARGE");
            T value;
            try {
                value = mapper.readerFor(type)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readValue(response.body());
                codec.validate(value); identityCheck.accept(value);
                if (status == 409 && !isDeclined(value)) throw new IllegalArgumentException();
            } catch (Exception exception) { throw failure(RemoteCallException.Kind.PROTOCOL, "REMOTE_INVALID_RESULT"); }
            return value;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt(); throw failure(RemoteCallException.Kind.UNKNOWN, "REMOTE_INTERRUPTED");
        } catch (IOException exception) { throw failure(RemoteCallException.Kind.UNKNOWN, "REMOTE_IO_UNKNOWN"); }
    }
    private boolean productNotStocked(HttpResponse<byte[]> response) {
        if (!"application/json".equalsIgnoreCase(response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].trim())) return false;
        try (var parser = mapper.getFactory().createParser(response.body())) {
            parser.enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            com.fasterxml.jackson.databind.JsonNode error = mapper.readTree(parser);
            if (error == null || parser.nextToken() != null) return false;
            if (!error.isObject() || error.size() != 3 || !error.path("message").isTextual()
                    || error.path("message").asText().isBlank() || !error.path("timestamp").isTextual()) return false;
            java.time.Instant.parse(error.path("timestamp").asText());
            return "PRODUCT_NOT_STOCKED".equals(error.path("errorCode").asText());
        } catch (Exception malformed) { return false; }
    }
    private boolean isDeclined(Object value) {
        var status = mapper.valueToTree(value).path("status").asText();
        return "DECLINED".equals(status);
    }
    public void require(boolean condition) { if (!condition) throw new IllegalArgumentException("Mismatched external result."); }
    private RemoteCallException failure(RemoteCallException.Kind kind, String code) { return new RemoteCallException(kind, code); }
}
