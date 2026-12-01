package edu.team.harbor.integration.e03;

import java.io.IOException;
import java.net.*;
import java.util.Set;
import java.util.concurrent.*;

/** Test-owned loopback link isolation; never stops a shared database or broker. */
final class ConnectionProxy implements AutoCloseable {
    private final ServerSocket listener;
    private final int upstreamPort;
    private final Set<Socket> active = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers = Executors.newCachedThreadPool(task -> {
        var thread = new Thread(task, "delivery-test-proxy"); thread.setDaemon(true); return thread;
    });
    private volatile boolean enabled = true;
    private volatile boolean closed;
    ConnectionProxy(int upstreamPort) throws IOException {
        this.upstreamPort = upstreamPort;
        listener = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        workers.submit(() -> {
            while (!closed) {
                try {
                    Socket client = listener.accept();
                    if (!enabled) { client.close(); continue; }
                    Socket upstream = new Socket("127.0.0.1", upstreamPort);
                    active.add(client); active.add(upstream);
                    if (!enabled) { close(client); close(upstream); continue; }
                    workers.submit(() -> copy(client, upstream)); workers.submit(() -> copy(upstream, client));
                } catch (IOException exception) { if (closed) return; }
            }
        });
    }
    int port() { return listener.getLocalPort(); }
    void enabled(boolean value) {
        enabled = value;
        if (!value) active.forEach(this::close);
    }
    private void copy(Socket from, Socket to) {
        try { from.getInputStream().transferTo(to.getOutputStream()); }
        catch (IOException ignored) { }
        finally { close(from); close(to); }
    }
    private void close(Socket socket) { active.remove(socket); try { socket.close(); } catch (IOException ignored) { } }
    @Override public void close() throws IOException {
        closed = true; listener.close(); active.forEach(this::close); workers.shutdownNow();
    }
}
