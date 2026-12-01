package edu.team.harbor.integration.full;

import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Predicate;

/** Test-only forwarding proxy. Effects always come from the actual upstream service. */
final class ResponseBoundaryProxy implements AutoCloseable {
    enum Boundary { BEFORE_REQUEST, AFTER_COMMIT, DROP_AFTER_COMMIT }
    record Request(String method, String path, String body) { }
    static final class Rule {
        final Predicate<Request> matches;
        final Boundary boundary;
        final CountDownLatch reached = new CountDownLatch(1), resume = new CountDownLatch(1);
        final AtomicBoolean claimed = new AtomicBoolean();
        volatile Request request;
        volatile int upstreamStatus;
        volatile String upstreamBody;
        Rule(Predicate<Request> matches, Boundary boundary) { this.matches = matches; this.boundary = boundary; }
        boolean await(Duration timeout) throws InterruptedException { return reached.await(timeout.toMillis(), TimeUnit.MILLISECONDS); }
        void release() { resume.countDown(); }
    }
    final HttpServer server;
    final ExecutorService workers = Executors.newFixedThreadPool(8);
    final AtomicReference<Rule> active = new AtomicReference<>();
    final AtomicReference<Throwable> failure = new AtomicReference<>();
    volatile Predicate<Request> blockedQueries = request -> false;
    final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    final int upstream;
    ResponseBoundaryProxy(int upstream) throws Exception {
        this.upstream = upstream;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); server.setExecutor(workers);
        server.createContext("/", this::forward); server.start();
    }
    int port() { return server.getAddress().getPort(); }
    String url() { return "http://127.0.0.1:" + port(); }
    Rule arm(Predicate<Request> predicate, Boundary boundary) {
        Rule previous = active.get();
        if (previous != null && previous.resume.getCount() != 0) throw new IllegalStateException("Release the previous fault first.");
        var rule = new Rule(predicate, boundary); active.set(rule); return rule;
    }
    void clear() { var rule = active.getAndSet(null); if (rule != null) rule.release(); blockedQueries = request -> false; }
    void forward(HttpExchange exchange) throws java.io.IOException {
        try {
            byte[] body = exchange.getRequestBody().readAllBytes();
            var incoming = new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), new String(body, StandardCharsets.UTF_8));
            if (blockedQueries.test(incoming)) { exchange.sendResponseHeaders(503, -1); return; }
            Rule rule = active.get(); boolean selected = rule != null && rule.matches.test(incoming) && rule.claimed.compareAndSet(false, true);
            if (selected) {
                rule.request = incoming;
                if (rule.boundary == Boundary.BEFORE_REQUEST) { rule.reached.countDown(); waitForRelease(rule); }
            }
            var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + upstream + exchange.getRequestURI())).timeout(Duration.ofSeconds(10));
            for (String name : new String[]{"Authorization", "Content-Type", "Cookie", "X-CSRF-TOKEN", "X-XSRF-TOKEN", "Idempotency-Key", "X-Correlation-Id"}) {
                String value = exchange.getRequestHeaders().getFirst(name); if (value != null) builder.header(name, value);
            }
            builder.method(incoming.method(), body.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
            var result = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (selected && rule.boundary != Boundary.BEFORE_REQUEST) {
                rule.upstreamStatus = result.statusCode(); rule.upstreamBody = new String(result.body(), StandardCharsets.UTF_8);
                // A latch means an actual response was obtained, not a fabricated success.
                if (rule.boundary == Boundary.DROP_AFTER_COMMIT) {
                    String resource = incoming.path();
                    blockedQueries = query -> query.method().equals("GET") &&
                            (query.path().equals(resource) || query.path().equals(resource.replaceFirst("/(commit|release|restore)$", "")));
                    rule.reached.countDown(); exchange.sendResponseHeaders(503, -1); return;
                }
                rule.reached.countDown(); waitForRelease(rule);
            }
            for (String name : new String[]{"Content-Type", "Location", "Set-Cookie"})
                for (String value : result.headers().allValues(name)) exchange.getResponseHeaders().add(name, value);
            if (result.body().length == 0) exchange.sendResponseHeaders(result.statusCode(), -1);
            else { exchange.sendResponseHeaders(result.statusCode(), result.body().length); exchange.getResponseBody().write(result.body()); }
        } catch (Exception exception) {
            // A downstream disconnect is expected when deliberately holding its response past its timeout.
            if (!(exception instanceof java.io.IOException) && !(exception instanceof InterruptedException)) failure.compareAndSet(null, exception);
            try { exchange.sendResponseHeaders(503, -1); } catch (java.io.IOException disconnected) { }
        } finally { exchange.close(); }
    }
    void waitForRelease(Rule rule) throws InterruptedException {
        if (!rule.resume.await(120, TimeUnit.SECONDS)) throw new IllegalStateException("Fault boundary was never released.");
    }
    @Override public void close() throws Exception {
        clear(); server.stop(0); workers.shutdownNow();
        if (!workers.awaitTermination(5, TimeUnit.SECONDS)) throw new IllegalStateException("Proxy workers did not stop.");
        if (failure.get() != null) throw new AssertionError("Fault fixture failed", failure.get());
    }
}
