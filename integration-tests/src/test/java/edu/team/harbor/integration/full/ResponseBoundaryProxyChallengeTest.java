package edu.team.harbor.integration.full;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Verifies that fault evidence really distinguishes pre-effect from post-effect loss. */
@Tag("challenge")
class ResponseBoundaryProxyChallengeTest {
    HttpServer upstream;
    ExecutorService executor;
    final AtomicInteger committed = new AtomicInteger();
    final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    @BeforeEach void prepare() throws Exception {
        executor = Executors.newFixedThreadPool(2); upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); upstream.setExecutor(executor);
        upstream.createContext("/", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes(); if (exchange.getRequestMethod().equals("PUT")) committed.incrementAndGet();
                byte[] body = "{\"status\":\"SUCCEEDED\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body);
            } finally { exchange.close(); }
        }); upstream.start();
    }
    @AfterEach void close() throws Exception { upstream.stop(0); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)); }
    CompletableFuture<HttpResponse<String>> send(ResponseBoundaryProxy proxy) {
        return client.sendAsync(HttpRequest.newBuilder(URI.create(proxy.url() + "/effect/one")).timeout(Duration.ofSeconds(10))
                .PUT(HttpRequest.BodyPublishers.ofString("{}" )).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void beforeBoundaryProvesUpstreamHasNotRunYet() throws Exception {
        try (var proxy = new ResponseBoundaryProxy(upstream.getAddress().getPort())) {
            var rule = proxy.arm(request -> request.method().equals("PUT"), ResponseBoundaryProxy.Boundary.BEFORE_REQUEST);
            var result = send(proxy); assertTrue(rule.await(Duration.ofSeconds(3))); assertEquals(0, committed.get()); assertFalse(result.isDone());
            rule.release(); assertEquals(200, result.get(5, TimeUnit.SECONDS).statusCode()); assertEquals(1, committed.get());
        }
    }

    @Test void afterBoundaryProvesUpstreamSuccessBeforeTheClientKnows() throws Exception {
        try (var proxy = new ResponseBoundaryProxy(upstream.getAddress().getPort())) {
            var rule = proxy.arm(request -> request.method().equals("PUT"), ResponseBoundaryProxy.Boundary.AFTER_COMMIT);
            var result = send(proxy); assertTrue(rule.await(Duration.ofSeconds(3))); assertEquals(1, committed.get()); assertFalse(result.isDone());
            assertEquals(200, rule.upstreamStatus); assertTrue(rule.upstreamBody.contains("SUCCEEDED"));
            rule.release(); assertEquals(200, result.get(5, TimeUnit.SECONDS).statusCode()); assertEquals(1, committed.get());
        }
    }

    @Test void lostResponseAndBlockedQueryDoNotUndoTheUpstreamEffect() throws Exception {
        try (var proxy = new ResponseBoundaryProxy(upstream.getAddress().getPort())) {
            var rule = proxy.arm(request -> request.method().equals("PUT"), ResponseBoundaryProxy.Boundary.DROP_AFTER_COMMIT);
            assertEquals(503, send(proxy).get(5, TimeUnit.SECONDS).statusCode()); assertTrue(rule.await(Duration.ofSeconds(3))); assertEquals(1, committed.get());
            var query = HttpRequest.newBuilder(URI.create(proxy.url() + "/effect/one")).timeout(Duration.ofSeconds(5)).GET().build();
            assertEquals(503, client.send(query, HttpResponse.BodyHandlers.ofString()).statusCode());
            proxy.clear(); assertEquals(200, client.send(query, HttpResponse.BodyHandlers.ofString()).statusCode()); assertEquals(1, committed.get());
        }
    }
}
