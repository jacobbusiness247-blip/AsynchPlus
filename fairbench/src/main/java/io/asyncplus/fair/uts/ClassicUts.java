package io.asyncplus.fair.uts;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Classic: a fixed pool. Each task explores up to {@code budget} nodes, then submits the
 * leftover stack as {@code parts} new tasks. Completion is tracked with a counter and a
 * monitor.
 */
public final class ClassicUts implements Uts {
    private final int budget;
    private final int parts;

    public ClassicUts(int budget, int parts) {
        this.budget = budget;
        this.parts = parts;
    }

    @Override
    public long count(Params p) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
        AtomicLong total = new AtomicLong(1);
        AtomicInteger pending = new AtomicInteger();
        Object done = new Object();
        try {
            submit(pool, Uts.rootStack(p), p, total, pending, done);
            synchronized (done) {
                while (pending.get() > 0) {
                    done.wait();
                }
            }
            return total.get();
        } finally {
            pool.shutdownNow();
        }
    }

    private void submit(ExecutorService pool, long[] stack, Params p, AtomicLong total, AtomicInteger pending,
                        Object done) {
        pending.incrementAndGet();
        pool.execute(() -> {
            try {
                Chunk c = Uts.explore(stack, budget, p);
                total.addAndGet(c.count());
                for (long[] piece : c.split(parts)) {
                    submit(pool, piece, p, total, pending, done);
                }
            } finally {
                if (pending.decrementAndGet() == 0) {
                    synchronized (done) {
                        done.notifyAll();
                    }
                }
            }
        });
    }
}
