package io.asyncplus;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.RecursiveTask;
import java.util.function.BiFunction;
import java.util.function.IntFunction;
import java.util.function.LongBinaryOperator;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The first version of {@link Par}, on a plain {@link ForkJoinPool} (kept for comparison).
 *
 * <p>Original description:
 * Fine-grained, nearly free parallelism: every {@link #both} call is a parallel opportunity,
 * however small, and the runtime decides which opportunities become real tasks.
 *
 * <p>An opportunity starts <em>latent</em>: {@code both(a, b, f)} records {@code b} on the
 * worker's own latent stack and runs {@code a} inline, as a plain call. If nothing promoted
 * {@code b} by the time {@code a} returns, {@code b} also runs inline, so an unused
 * opportunity costs an array push and pop. A promotion turns the <em>oldest</em> latent
 * opportunity of the worker (the biggest piece of remaining work) into a fork/join task that
 * an idle worker can steal. When promotion happens is the {@link Par.Policy}:</p>
 *
 * <ul>
 *   <li>{@code LAZY} - lazy task creation (Mohr, Kranz and Halstead 1990): promote when the
 *       worker's deque has no surplus tasks, that is when other workers may be idle;</li>
 *   <li>{@code HEARTBEAT} - heartbeat scheduling (Acar et al. 2018): promote once per
 *       heartbeat of work on each worker, which bounds the overhead at any grain;</li>
 *   <li>{@code EAGER} - fork every opportunity (what naive spawning does);</li>
 *   <li>{@code SPLIT} - lazy binary splitting (Tzannes et al. 2010) with no latent stack:
 *       every few calls, fork the current opportunity if the worker's deque is empty;
 *       otherwise run both sides inline with no bookkeeping at all;</li>
 *   <li>{@code NONE} - never promote (measures the cost of the latent stack itself).</li>
 * </ul>
 *
 * <p>Code inside {@code both} must not share mutable state except through {@link Guards}
 * or other thread-safe objects: either side may run on another core.</p>
 */
public final class ParFj {
    

    private static volatile Par.Policy policy = Par.Policy.LAZY;
    private static volatile long heartbeatNanos = 30_000;
    private static final int CHECK_EVERY = 32;
    private static volatile ForkJoinPool pool = newPool(Runtime.getRuntime().availableProcessors());
    private static final java.util.concurrent.atomic.LongAdder TASKS = new java.util.concurrent.atomic.LongAdder();

    private ParFj() {
    }

    public static void setPolicy(Par.Policy p) {
        policy = p;
    }

    public static Par.Policy policy() {
        return policy;
    }

    public static void setHeartbeat(long nanos) {
        heartbeatNanos = nanos;
    }

    /** Replaces the worker pool (for example to use a given number of workers). */
    public static void setParallelism(int workers) {
        ForkJoinPool old = pool;
        pool = newPool(workers);
        old.shutdown();
    }

    /** Number of opportunities turned into real tasks since the last reset. */
    public static long tasksCreated() {
        return TASKS.sum();
    }

    public static void resetTasksCreated() {
        TASKS.reset();
    }

    public static ForkJoinPool pool() {
        return pool;
    }

    private static ForkJoinPool newPool(int n) {
        return new ForkJoinPool(n, Worker::new, null, false);
    }

    /** Runs {@code body} on the Par workers and returns its value. */
    public static <T> T run(Supplier<T> body) {
        if (Thread.currentThread() instanceof Worker w && w.getPool() == pool) {
            return body.get();
        }
        return pool.invoke(new Task<>(body));
    }

    /**
     * Parallel opportunity: evaluates {@code a} and {@code b}, possibly at the same time,
     * and combines them with {@code f}. Costs about as much as two calls when not used.
     */
    public static <A, B, R> R both(Supplier<A> a, Supplier<B> b, BiFunction<? super A, ? super B, ? extends R> f) {
        if (!(Thread.currentThread() instanceof Worker w)) {
            return run(() -> both(a, b, f));
        }
        Par.Policy p = policy;
        if (p == Par.Policy.EAGER) {
            Task<B> t = new Task<>(b);
            TASKS.increment();
            t.fork();
            A va = a.get();
            B vb = t.tryUnfork() ? b.get() : t.join();
            return f.apply(va, vb);
        }
        if (p == Par.Policy.SPLIT) {
            if (--w.countdown <= 0) {
                w.countdown = CHECK_EVERY;
                if (ForkJoinTask.getSurplusQueuedTaskCount() < 1) {
                    Task<B> t = new Task<>(b);
                    TASKS.increment();
                    t.fork();
                    A va = a.get();
                    B vb = t.tryUnfork() ? b.get() : t.join();
                    return f.apply(va, vb);
                }
            }
            return f.apply(a.get(), b.get());
        }
        int slot = w.push(b);
        if (p != Par.Policy.NONE && --w.countdown <= 0) {
            w.countdown = CHECK_EVERY;
            w.maybePromote(p);
        }
        A va;
        try {
            va = a.get();
        } catch (RuntimeException | Error e) {
            w.abandon(slot);
            throw e;
        }
        @SuppressWarnings("unchecked")
        Task<B> t = (Task<B>) w.pop(slot);
        B vb = t == null ? b.get() : (t.tryUnfork() ? b.get() : t.join());
        return f.apply(va, vb);
    }

    /** {@link #both} for {@code long} values, with no boxing on the common (unpromoted) path. */
    public static long bothLong(LongSupplier a, LongSupplier b, LongBinaryOperator f) {
        if (!(Thread.currentThread() instanceof Worker w)) {
            return run(() -> bothLong(a, b, f));
        }
        Par.Policy p = policy;
        if (p == Par.Policy.EAGER || p == Par.Policy.SPLIT) {
            return both(a::getAsLong, b::getAsLong, f::applyAsLong);
        }
        int slot = w.push(b);
        if (p != Par.Policy.NONE && --w.countdown <= 0) {
            w.countdown = CHECK_EVERY;
            w.maybePromote(p);
        }
        long va;
        try {
            va = a.getAsLong();
        } catch (RuntimeException | Error e) {
            w.abandon(slot);
            throw e;
        }
        Task<?> t = w.pop(slot);
        long vb;
        if (t == null) {
            vb = b.getAsLong();
        } else if (t.tryUnfork()) {
            vb = b.getAsLong();
        } else {
            vb = (Long) t.join();
        }
        return f.applyAsLong(va, vb);
    }

    /** Parallel opportunity over {@code 0..n-1}: a balanced tree of {@link #both} calls. */
    public static <T> T reduce(int n, IntFunction<T> item, BiFunction<T, T, T> combine) {
        return reduce(0, n, item, combine);
    }

    private static <T> T reduce(int lo, int hi, IntFunction<T> item, BiFunction<T, T, T> combine) {
        if (hi - lo == 1) {
            return item.apply(lo);
        }
        int mid = (lo + hi) >>> 1;
        return both(() -> reduce(lo, mid, item, combine), () -> reduce(mid, hi, item, combine), combine);
    }

    static final class Task<T> extends RecursiveTask<T> {
        private final Supplier<T> body;

        Task(Supplier<T> body) {
            this.body = body;
        }

        @Override
        protected T compute() {
            return body.get();
        }
    }

    /** A Par worker with its latent-opportunity stack. Only the owning thread touches it. */
    static final class Worker extends ForkJoinWorkerThread {
        private Object[] latent = new Object[64]; // Supplier or LongSupplier
        private Task<?>[] promoted = new Task<?>[64];
        private int top;
        private int oldest; // index of the oldest opportunity not yet promoted
        int countdown = CHECK_EVERY;
        private long lastBeat = System.nanoTime();

        Worker(ForkJoinPool p) {
            super(p);
        }

        int push(Object b) {
            if (top == latent.length) {
                latent = java.util.Arrays.copyOf(latent, top * 2);
                promoted = java.util.Arrays.copyOf(promoted, top * 2);
            }
            latent[top] = b; // promoted[top] is always null here: pop clears it
            return top++;
        }

        Task<?> pop(int slot) {
            top = slot;
            if (oldest > slot) {
                oldest = slot;
            }
            // latent[slot] is left in place (overwritten by the next push) to save a
            // write barrier per call; only a promoted slot needs clearing.
            Task<?> t = promoted[slot];
            if (t != null) {
                promoted[slot] = null;
            }
            return t;
        }

        void abandon(int slot) {
            Task<?> t = pop(slot);
            if (t != null && !t.tryUnfork()) {
                t.quietlyJoin();
            }
        }

        void maybePromote(Par.Policy p) {
            if (oldest >= top) {
                return;
            }
            boolean go;
            if (p == Par.Policy.LAZY) {
                go = ForkJoinTask.getSurplusQueuedTaskCount() < 1;
            } else {
                long now = System.nanoTime();
                go = now - lastBeat >= heartbeatNanos;
                if (go) {
                    lastBeat = now;
                }
            }
            if (go) {
                int i = oldest++;
                Object b = latent[i];
                Task<?> t = b instanceof Supplier<?> s ? new Task<>(s) : new Task<>(((LongSupplier) b)::getAsLong);
                promoted[i] = t;
                TASKS.increment();
                t.fork();
            }
        }
    }
}
