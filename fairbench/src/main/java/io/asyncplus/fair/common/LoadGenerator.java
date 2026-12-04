package io.asyncplus.fair.common;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * Open-loop load: requests start on a fixed schedule whether or not earlier ones have
 * finished, and latency is measured from the scheduled start, so a slow system cannot
 * hide its queueing delay (no coordinated omission). Each request runs on its own
 * virtual thread, as in a modern server.
 */
public final class LoadGenerator {

    @FunctionalInterface
    public interface Request {
        /** Handles request {@code i}; returns true if it succeeded. */
        boolean handle(int i) throws Exception;
    }

    public record Stats(int requests, int ok, double ratePerSec, double p50, double p90, double p99, double p999,
                        double max, double mean) {
        public String csv(String problem, String style) {
            return String.format("%s,%s,%d,%d,%.0f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f", problem, style, requests, ok,
                    ratePerSec, p50, p90, p99, p999, max, mean);
        }

        public static String header() {
            return "problem,style,requests,ok,rate_per_s,p50_ms,p90_ms,p99_ms,p999_ms,max_ms,mean_ms";
        }
    }

    public static Stats run(double ratePerSec, int requests, Request req) throws InterruptedException {
        double[] latency = new double[requests];
        AtomicLong ok = new AtomicLong();
        CountDownLatch done = new CountDownLatch(requests);
        long intervalNanos = (long) (1e9 / ratePerSec);
        long start = System.nanoTime() + 50_000_000L;
        try (ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < requests; i++) {
                long scheduled = start + i * intervalNanos;
                long wait = scheduled - System.nanoTime();
                if (wait > 0) {
                    LockSupport.parkNanos(wait);
                }
                int idx = i;
                ex.execute(() -> {
                    try {
                        if (req.handle(idx)) {
                            ok.incrementAndGet();
                        }
                    } catch (Exception ignored) {
                        // counted as a failure
                    } finally {
                        latency[idx] = (System.nanoTime() - scheduled) / 1e6;
                        done.countDown();
                    }
                });
            }
            done.await();
        }
        double[] sorted = latency.clone();
        Arrays.sort(sorted);
        double mean = Arrays.stream(sorted).average().orElse(0);
        return new Stats(requests, (int) ok.get(), ratePerSec, pct(sorted, 50), pct(sorted, 90), pct(sorted, 99),
                pct(sorted, 99.9), sorted[sorted.length - 1], mean);
    }

    static double pct(double[] sorted, double p) {
        int i = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    private LoadGenerator() {
    }

}
