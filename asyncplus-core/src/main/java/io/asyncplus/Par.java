package io.asyncplus;

import io.asyncplus.Scheduler.Job;
import io.asyncplus.Scheduler.ValueJob;
import io.asyncplus.Scheduler.Worker;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiFunction;
import java.util.function.IntFunction;
import java.util.function.LongBinaryOperator;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Fine-grained, nearly free parallelism: every {@link #both} call is a parallel opportunity,
 * however small, and the runtime decides which opportunities become real tasks.
 *
 * <p>An opportunity starts <em>latent</em>: {@code both(a, b, f)} records {@code b} on the
 * worker's own latent stack and runs {@code a} inline, as a plain call. If nothing promoted
 * {@code b} by the time {@code a} returns, {@code b} also runs inline, so an unused
 * opportunity costs an array store and a check. A promotion turns the <em>oldest</em> latent
 * opportunity of the worker (the biggest piece of remaining work) into a task on the worker's
 * deque, where a hungry worker can steal it. When promotion happens is the {@link Policy}:</p>
 *
 * <ul>
 *   <li>{@code LAZY} - lazy task creation (Mohr, Kranz and Halstead 1990): promote when some
 *       worker is looking for work and this worker has no task waiting to be stolen;</li>
 *   <li>{@code HEARTBEAT} - heartbeat scheduling (Acar et al. 2018): promote once per
 *       heartbeat of work on each worker, which bounds the overhead at any grain;</li>
 *   <li>{@code EAGER} - turn every opportunity into a task (what naive spawning does);</li>
 *   <li>{@code NONE} - never promote (measures the cost of the latent stack itself).</li>
 * </ul>
 *
 * <p>Tasks run on a {@link Scheduler}: per-NUMA-node worker groups, hierarchical stealing,
 * padded hot fields. Code inside {@code both} must not share mutable state except through
 * {@link Guards} or other thread-safe objects: either side may run on another core.</p>
 */
public final class Par {
    public enum Policy { NONE, EAGER, LAZY, HEARTBEAT, SPLIT }

    private static volatile Policy policy = Policy.LAZY;
    private static volatile long heartbeatNanos = 30_000;
    private static final int CHECK_EVERY = 32;
    private static volatile Scheduler sched;
    private static final LongAdder TASKS = new LongAdder();

    private Par() {
    }

    public static void setPolicy(Policy p) {
        policy = p;
    }

    public static Policy policy() {
        return policy;
    }

    public static void setHeartbeat(long nanos) {
        heartbeatNanos = nanos;
    }

    /** The scheduler (created on first use with one worker per available processor). */
    public static Scheduler scheduler() {
        Scheduler s = sched;
        if (s == null) {
            synchronized (Par.class) {
                s = sched;
                if (s == null) {
                    s = new Scheduler(Runtime.getRuntime().availableProcessors());
                    sched = s;
                }
            }
        }
        return s;
    }

    /** Replaces the scheduler (for example to use a given number of workers or layout). */
    public static synchronized void setScheduler(Scheduler s) {
        Scheduler old = sched;
        sched = s;
        if (old != null && old != s) {
            old.shutdown();
        }
    }

    public static void setParallelism(int workers) {
        setScheduler(new Scheduler(workers));
    }

    /** Number of opportunities turned into real tasks since the last reset. */
    public static long tasksCreated() {
        return TASKS.sum();
    }

    public static void resetTasksCreated() {
        TASKS.reset();
    }

    /** Runs {@code body} on the Par workers and returns its value. */
    public static <T> T run(Supplier<T> body) {
        Scheduler s = scheduler();
        if (Thread.currentThread() instanceof Worker w && w.sched == s) {
            return body.get();
        }
        return s.invoke(body);
    }

    /**
     * Parallel opportunity: evaluates {@code a} and {@code b}, possibly at the same time,
     * and combines them with {@code f}. Costs a few nanoseconds when not used.
     */
    public static <A, B, R> R both(Supplier<A> a, Supplier<B> b, BiFunction<? super A, ? super B, ? extends R> f) {
        if (!(Thread.currentThread() instanceof Worker w)) {
            return run(() -> both(a, b, f));
        }
        Policy p = policy;
        if (p == Policy.EAGER || p == Policy.SPLIT) {
            ValueJob<B> job = new ValueJob<>(b);
            if (!w.push(job)) {
                return f.apply(a.get(), b.get());
            }
            TASKS.increment();
            w.sched.wakeOne(w.group);
            A va = a.get();
            return f.apply(va, takeBack(w, job, b));
        }
        int slot = push(w, b);
        if (p != Policy.NONE && --w.countdown <= 0) {
            w.countdown = CHECK_EVERY;
            maybePromote(w, p);
        }
        A va;
        try {
            va = a.get();
        } catch (RuntimeException | Error e) {
            abandon(w, slot);
            throw e;
        }
        @SuppressWarnings("unchecked")
        ValueJob<B> t = (ValueJob<B>) pop(w, slot);
        B vb = t == null ? b.get() : takeBack(w, t, b);
        return f.apply(va, vb);
    }

    /** {@link #both} for {@code long} values, with no boxing on the common (unpromoted) path. */
    public static long bothLong(LongSupplier a, LongSupplier b, LongBinaryOperator f) {
        if (!(Thread.currentThread() instanceof Worker w)) {
            return run(() -> bothLong(a, b, f));
        }
        Policy p = policy;
        if (p == Policy.EAGER || p == Policy.SPLIT) {
            return both(a::getAsLong, b::getAsLong, f::applyAsLong);
        }
        int slot = push(w, b);
        if (p != Policy.NONE && --w.countdown <= 0) {
            w.countdown = CHECK_EVERY;
            maybePromote(w, p);
        }
        long va;
        try {
            va = a.getAsLong();
        } catch (RuntimeException | Error e) {
            abandon(w, slot);
            throw e;
        }
        Job t = pop(w, slot);
        long vb;
        if (t == null) {
            vb = b.getAsLong();
        } else {
            @SuppressWarnings("unchecked")
            ValueJob<Long> lt = (ValueJob<Long>) t;
            vb = takeBack(w, lt, b::getAsLong);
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

    // ------------------------------------------------------------------ latent stack

    private static int push(Worker w, Object b) {
        int top = w.top;
        if (top == w.latent.length) {
            w.latent = java.util.Arrays.copyOf(w.latent, top * 2);
            w.promoted = java.util.Arrays.copyOf(w.promoted, top * 2);
        }
        w.latent[top] = b; // promoted[top] is always null here: pop clears it
        w.top = top + 1;
        return top;
    }

    /**
     * Ends a frame; returns its job if the opportunity was promoted. latent[slot] is left for
     * the next push to overwrite, which saves a write barrier per call.
     */
    private static Job pop(Worker w, int slot) {
        w.top = slot;
        if (w.oldest > slot) {
            w.oldest = slot;
        }
        Job t = w.promoted[slot];
        if (t != null) {
            w.promoted[slot] = null;
        }
        return t;
    }

    private static void abandon(Worker w, int slot) {
        Job t = pop(w, slot);
        if (t != null && w.pop() == null) {
            w.join(t);
        }
    }

    /** The frame's own promoted job: run it here if no thief took it, else wait for the thief. */
    private static <B> B takeBack(Worker w, ValueJob<B> job, Supplier<B> b) {
        Job j = w.pop();
        if (j == job) {
            return b.get();
        }
        if (j != null) {
            throw new IllegalStateException("Par: deque out of order");
        }
        w.join(job);
        return job.get();
    }

    private static void maybePromote(Worker w, Policy p) {
        if (w.oldest >= w.top) {
            return;
        }
        boolean go;
        if (p == Policy.LAZY) {
            go = w.queueEmpty() && w.sched.anyHungry();
        } else {
            long now = System.nanoTime();
            go = now - w.lastBeat >= heartbeatNanos;
            if (go) {
                w.lastBeat = now;
            }
        }
        if (go) {
            int i = w.oldest;
            Object b = w.latent[i];
            Job job = b instanceof Supplier<?> s ? new ValueJob<>(s) : new ValueJob<>(((LongSupplier) b)::getAsLong);
            if (w.push(job)) {
                w.oldest = i + 1;
                w.promoted[i] = job;
                TASKS.increment();
                w.sched.wakeOne(w.group);
            }
        }
    }
}
