package io.asyncplus.projects.common;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Simulated remote calls shared by every implementation, so that all versions of a
 * project see exactly the same latency distribution. A call blocks the calling thread
 * like real network I/O and responds to interruption.
 */
public final class Sim {
    private static final AtomicLong CALLS = new AtomicLong();
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger();

    private Sim() {
    }

    /** Blocks for {@code millis} like a remote call. */
    public static void io(double millis) throws InterruptedException {
        CALLS.incrementAndGet();
        IN_FLIGHT.incrementAndGet();
        try {
            long nanos = (long) (millis * 1_000_000);
            Thread.sleep(nanos / 1_000_000, (int) (nanos % 1_000_000));
        } finally {
            IN_FLIGHT.decrementAndGet();
        }
    }

    /**
     * Latency with a heavy tail: {@code base} ms most of the time, and
     * {@code base * slowFactor} ms with probability {@code slowChance}.
     */
    public static double latency(double base, double slowChance, double slowFactor) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        double jitter = base * (0.8 + 0.4 * r.nextDouble());
        return r.nextDouble() < slowChance ? jitter * slowFactor : jitter;
    }

    /** Total simulated calls made so far (to measure wasted work). */
    public static long calls() {
        return CALLS.get();
    }

    /** Simulated calls still running (to detect leaked work after a timeout). */
    public static int inFlight() {
        return IN_FLIGHT.get();
    }

    public static void resetCalls() {
        CALLS.set(0);
    }
}
