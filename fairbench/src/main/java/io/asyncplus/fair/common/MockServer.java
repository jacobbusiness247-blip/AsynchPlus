package io.asyncplus.fair.common;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * A real HTTP server on localhost that plays the remote services (microservices, model
 * endpoints, tools). Each endpoint has a latency profile with a heavy tail, an optional
 * error rate and an optional concurrency cap that answers 429 when exceeded. Latency is
 * served by sleeping on a virtual thread, so the server itself uses little CPU.
 */
public final class MockServer implements AutoCloseable {

    /** Latency profile: base ms with ±20% jitter; with probability slowChance it is slowFactor times longer. */
    public record Profile(double baseMs, double slowChance, double slowFactor, double errorRate, int maxConcurrent) {
        public static Profile of(double baseMs) {
            return new Profile(baseMs, 0.05, 5, 0, Integer.MAX_VALUE);
        }

        public Profile errors(double rate) {
            return new Profile(baseMs, slowChance, slowFactor, rate, maxConcurrent);
        }

        public Profile cap(int max) {
            return new Profile(baseMs, slowChance, slowFactor, errorRate, max);
        }

        public Profile tail(double chance, double factor) {
            return new Profile(baseMs, chance, factor, errorRate, maxConcurrent);
        }

        double sample() {
            ThreadLocalRandom r = ThreadLocalRandom.current();
            double v = baseMs * (0.8 + 0.4 * r.nextDouble());
            return r.nextDouble() < slowChance ? v * slowFactor : v;
        }
    }

    private final HttpServer server;
    private final AtomicLong requests = new AtomicLong();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger peakInFlight = new AtomicInteger();
    private final Map<String, AtomicInteger> perEndpoint = new HashMap<>();
    private final Map<String, AtomicInteger> peakPerEndpoint = new HashMap<>();

    public MockServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4096);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    }

    /** Adds an endpoint; {@code body} maps the query parameters to the response text. */
    public MockServer endpoint(String path, Profile profile, Function<Map<String, String>, String> body) {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        perEndpoint.put(path, active);
        peakPerEndpoint.put(path, peak);
        server.createContext(path, ex -> handle(ex, profile, body, active, peak));
        return this;
    }

    public MockServer start() {
        server.start();
        return this;
    }

    public URI uri(String pathAndQuery) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + pathAndQuery);
    }

    public long requests() {
        return requests.get();
    }

    public int inFlight() {
        return inFlight.get();
    }

    public int peakInFlight(String path) {
        return peakPerEndpoint.get(path).get();
    }

    public void resetCounters() {
        requests.set(0);
        peakInFlight.set(0);
        peakPerEndpoint.values().forEach(p -> p.set(0));
    }

    private void handle(HttpExchange ex, Profile p, Function<Map<String, String>, String> body,
                        AtomicInteger active, AtomicInteger peak) throws IOException {
        requests.incrementAndGet();
        int now = active.incrementAndGet();
        peak.accumulateAndGet(now, Math::max);
        peakInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
        try {
            if (now > p.maxConcurrent()) {
                respond(ex, 429, "rate limited");
                return;
            }
            try {
                Thread.sleep((long) p.sample());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (ThreadLocalRandom.current().nextDouble() < p.errorRate()) {
                respond(ex, 500, "error");
                return;
            }
            respond(ex, 200, body.apply(query(ex.getRequestURI())));
        } finally {
            active.decrementAndGet();
            inFlight.decrementAndGet();
            ex.close();
        }
    }

    private static void respond(HttpExchange ex, int code, String text) throws IOException {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        } catch (IOException ignored) {
            // client gave up (timeout or cancellation)
        }
    }

    static Map<String, String> query(URI uri) {
        Map<String, String> q = new HashMap<>();
        String raw = uri.getRawQuery();
        if (raw == null) {
            return q;
        }
        for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) {
                q.put(kv.substring(0, i), kv.substring(i + 1));
            }
        }
        return q;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
