package io.github.airajena.nirnay.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

/** A bank that does exactly what a test tells it, and remembers every call. */
final class FakeBank implements AutoCloseable {

    /** Writes an answer, or does not. */
    @FunctionalInterface
    interface Behaviour {
        void answer(HttpExchange exchange, String reference) throws IOException;
    }

    record Call(String method, String bank, String reference, String key, String body, Instant at) {}

    private final HttpServer server;
    private final CountDownLatch closed = new CountDownLatch(1);
    private final Map<String, Behaviour> behaviours = new ConcurrentHashMap<>();
    private final Queue<Call> calls = new ConcurrentLinkedQueue<>();

    FakeBank() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/banks/", this::handle);
        server.start();
    }

    URI url() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/banks");
    }

    /** For all payments and checks whose reference starts like this. */
    void onReference(String start, Behaviour behaviour) {
        behaviours.put(start, behaviour);
    }

    List<Call> calls(String method, String referenceStart) {
        return calls.stream()
                .filter(call ->
                        call.method().startsWith(method) && call.reference().startsWith(referenceStart))
                .toList();
    }

    static Behaviour says(String status) {
        return says(200, status);
    }

    static Behaviour says(int code, String status) {
        return (exchange, reference) ->
                send(exchange, code, "{\"reference\":\"" + reference + "\",\"status\":\"" + status + "\"}");
    }

    static Behaviour sends(int code, String body) {
        return (exchange, _) -> send(exchange, code, body);
    }

    /** Keeps the connection open and says nothing until the end of the test. */
    Behaviour hangs() {
        return (_, _) -> sleepUntilClosed();
    }

    /** Takes the request and closes the connection. */
    static Behaviour hangsUp() {
        return (_, _) -> {};
    }

    /** Sends the headers and the first bytes, and then nothing. */
    Behaviour stopsInTheMiddle() {
        return (exchange, _) -> {
            exchange.sendResponseHeaders(200, 1_000);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            sleepUntilClosed();
        };
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String[] path = exchange.getRequestURI().getPath().split("/", -1);
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String reference = path.length > 4 ? path[4] : body.replaceAll(".*\"reference\":\"([^\"]*)\".*", "$1");
            calls.add(new Call(
                    exchange.getRequestMethod(),
                    path[2],
                    reference,
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    body,
                    Instant.now()));
            Behaviour behaviour = behaviours.entrySet().stream()
                    .filter(entry -> reference.startsWith(entry.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(says("PAID"));
            behaviour.answer(exchange, reference);
        }
    }

    private static void send(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private void sleepUntilClosed() {
        try {
            closed.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        closed.countDown();
        server.stop(0);
    }
}
