package edu.team.harbor.integration.full;

import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Forwards to the real Bank, then hides a committed success; never fabricates a payment. */
final class BankResponseProxy implements AutoCloseable {
    final HttpServer server;
    final ExecutorService workers = Executors.newCachedThreadPool();
    final AtomicBoolean armed = new AtomicBoolean();
    final AtomicInteger dropped = new AtomicInteger();
    volatile boolean hold;
    BankResponseProxy(int upstream) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(workers);
        var client = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(2)).build();
        server.createContext("/", exchange -> {
            try {
                if (hold) { exchange.sendResponseHeaders(503, -1); return; }
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + upstream + exchange.getRequestURI()))
                        .timeout(java.time.Duration.ofSeconds(5)).header("Authorization", exchange.getRequestHeaders().getFirst("Authorization"));
                if (exchange.getRequestMethod().equals("PUT")) request.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody().readAllBytes()));
                else request.GET();
                var response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                if (exchange.getRequestMethod().equals("PUT") && exchange.getRequestURI().getPath().startsWith("/internal/v1/transfers/")
                        && response.statusCode() == 200 && new String(response.body(), java.nio.charset.StandardCharsets.UTF_8).contains("SUCCEEDED") && armed.compareAndSet(true, false)) {
                    dropped.incrementAndGet(); hold = true; exchange.sendResponseHeaders(503, -1); return;
                }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(response.statusCode(), response.body().length); exchange.getResponseBody().write(response.body());
            } catch (Exception unavailable) { try { exchange.sendResponseHeaders(503, -1); } catch (Exception ignored) { } }
            finally { exchange.close(); }
        }); server.start();
    }
    int port() { return server.getAddress().getPort(); }
    @Override public void close() { server.stop(0); workers.shutdownNow(); }
}
