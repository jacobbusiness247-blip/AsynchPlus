package io.asyncplus;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;

/**
 * Caps how many expressions guarded by {@link Async#limit} run at the same time.
 * Waiting expressions hold no thread; they are queued and started in FIFO order.
 */
public final class Limiter {
    private final Object lock = new Object();
    private final Queue<CompletableFuture<Void>> waiting = new ArrayDeque<>();
    private int available;

    public Limiter(int permits) {
        if (permits < 1) {
            throw new IllegalArgumentException("permits must be at least 1");
        }
        this.available = permits;
    }

    CompletableFuture<Void> acquire() {
        synchronized (lock) {
            if (available > 0) {
                available--;
                return CompletableFuture.completedFuture(null);
            }
            CompletableFuture<Void> f = new CompletableFuture<>();
            waiting.add(f);
            return f;
        }
    }

    void release() {
        CompletableFuture<Void> next;
        synchronized (lock) {
            while ((next = waiting.poll()) != null) {
                if (!next.isDone()) {
                    break;
                }
            }
            if (next == null) {
                available++;
                return;
            }
        }
        if (!next.complete(null)) {
            release(); // the waiter was cancelled in the meantime; pass the permit on
        }
    }
}
