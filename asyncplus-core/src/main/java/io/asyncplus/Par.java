package io.asyncplus;

import io.asyncplus.Scheduler.Job;
import io.asyncplus.Scheduler.ValueJob;
import io.asyncplus.Scheduler.Worker;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiFunction;
import java.util.function.IntFunction;
import java.util.function.LongBinaryOperator;
import java.util.function.LongSupplier;
import java.util.function.IntToLongFunction;
import java.util.function.ToLongFunction;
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

    // ------------------------------------------------------------------ deadlines

    private static volatile boolean expired;
    private static final java.util.concurrent.ScheduledExecutorService TIMER =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "asyncplus-deadline");
                t.setDaemon(true);
                return t;
            });

    /**
     * Runs {@code body} on the Par workers with a deadline: from {@code deadlineNanos} (a
     * {@link System#nanoTime()} value) on, {@link #expired()} is true for every task of this run,
     * wherever it was stolen to. A timer thread flips one flag at the deadline, so checking it
     * costs one volatile read instead of a clock read. Code marks the work it may drop with
     * {@code if (Par.expired()) ...}; one deadline scope at a time.
     */
    public static <T> T withDeadline(long deadlineNanos, Supplier<T> body) {
        long wait = deadlineNanos - System.nanoTime();
        expired = wait <= 0;
        java.util.concurrent.ScheduledFuture<?> f = wait > 0
                ? TIMER.schedule(() -> expired = true, wait, java.util.concurrent.TimeUnit.NANOSECONDS) : null;
        try {
            return run(body);
        } finally {
            if (f != null) {
                f.cancel(false);
            }
            expired = false;
        }
    }

    /** True once the deadline of the current {@link #withDeadline} run has passed. */
    public static boolean expired() {
        return expired;
    }

    /** Max nesting of {@link #awaitHelping} waits on one worker's stack. */
    static final int MAX_HELP_DEPTH = Integer.getInteger("asyncplus.maxHelpDepth", 256);

    /**
     * Waits until {@code f} completes. On a Par worker the wait is productive: every latent
     * opportunity of the worker becomes a task first (so the rest of the program does not wait
     * behind, say, one I/O call), and while waiting the worker runs other jobs, including those
     * tasks. Elsewhere it returns at once and the caller blocks as usual.
     */
    static void awaitHelping(java.util.concurrent.CompletableFuture<?> f) {
        if (f.isDone() || !(Thread.currentThread() instanceof Worker w) || w.helpDepth >= MAX_HELP_DEPTH) {
            return;
        }
        promoteAll(w);
        Job marker = new Scheduler.RunJob(() -> { });
        f.whenComplete((v, e) -> marker.run());
        w.helpDepth++;
        try {
            w.join(marker, true, true);
        } finally {
            w.helpDepth--;
        }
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
            A va;
            try {
                va = a.get();
            } catch (RuntimeException | Error e) {
                if (w.pop() == null) {
                    w.join(job); // a thief has it: wait, so nothing of this call outlives it
                }
                throw e;
            }
            return f.apply(va, takeBack(w, job, b));
        }
        if (isDeep(w)) {
            return f.apply(a.get(), b.get());
        }
        int slot = push(w, b);
        if (p != Policy.NONE && --w.countdown <= 0) {
            check(w, p);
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
        if (isDeep(w)) {
            return f.applyAsLong(a.getAsLong(), b.getAsLong());
        }
        int slot = push(w, b);
        if (p != Policy.NONE && --w.countdown <= 0) {
            check(w, p);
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

    /**
     * Allocation-free form for the most common shape of divide and conquer, the same function
     * on two arguments: {@code f(g(x), g(y))}. With a non-capturing {@code g} (a static method
     * reference) nothing is allocated unless the opportunity is promoted.
     */
    public static long bothLong(IntToLongFunction g, int x, int y, LongBinaryOperator f) {
        if (!(Thread.currentThread() instanceof Worker w) || policy == Policy.EAGER || policy == Policy.SPLIT) {
            return bothLong(() -> g.applyAsLong(x), () -> g.applyAsLong(y), f);
        }
        if (isDeep(w)) {
            return f.applyAsLong(g.applyAsLong(x), g.applyAsLong(y));
        }
        int slot = pushArg(w, g, y);
        Policy p = policy;
        if (p != Policy.NONE && --w.countdown <= 0) {
            check(w, p);
        }
        long va;
        try {
            va = g.applyAsLong(x);
        } catch (RuntimeException | Error e) {
            abandon(w, slot);
            throw e;
        }
        Job t = pop(w, slot);
        long vb;
        if (t == null) {
            vb = g.applyAsLong(y);
        } else {
            @SuppressWarnings("unchecked")
            ValueJob<Long> lt = (ValueJob<Long>) t;
            vb = takeBack(w, lt, () -> g.applyAsLong(y));
        }
        return f.applyAsLong(va, vb);
    }

    /** Allocation-free form for object arguments: {@code f(g(x), g(y))}. */
    public static <T> long bothLong(ToLongFunction<? super T> g, T x, T y, LongBinaryOperator f) {
        if (!(Thread.currentThread() instanceof Worker w) || policy == Policy.EAGER || policy == Policy.SPLIT) {
            return bothLong(() -> g.applyAsLong(x), () -> g.applyAsLong(y), f);
        }
        if (isDeep(w)) {
            return f.applyAsLong(g.applyAsLong(x), g.applyAsLong(y));
        }
        int slot = pushObj(w, g, y);
        Policy p = policy;
        if (p != Policy.NONE && --w.countdown <= 0) {
            check(w, p);
        }
        long va;
        try {
            va = g.applyAsLong(x);
        } catch (RuntimeException | Error e) {
            abandon(w, slot);
            throw e;
        }
        Job t = pop(w, slot);
        long vb;
        if (t == null) {
            vb = g.applyAsLong(y);
        } else {
            @SuppressWarnings("unchecked")
            ValueJob<Long> lt = (ValueJob<Long>) t;
            vb = takeBack(w, lt, () -> g.applyAsLong(y));
        }
        return f.applyAsLong(va, vb);
    }

    /**
     * Sum of {@code body(i)} for {@code i} in {@code [lo, hi)}, with every remaining part of
     * the loop a parallel opportunity. The loop runs as a plain loop; when the runtime promotes
     * it, the upper half of the iterations still to do becomes a task and the loop continues
     * with the lower half (loop splitting as in heartbeat scheduling). No allocation per
     * iteration. The compiler step turns {@code for (int i = lo; i < hi; i++) acc += f(i);}
     * into this.
     */
    /** Unpromoted opportunities a worker keeps before code compiled with {@code @Parallel} switches to its sequential clone. */
    static final int DEEP = deepSetting();

    /**
     * {@code -Dasyncplus.deep=N}, or {@code auto} for log2(cores) + 4: a machine with more cores
     * needs more opportunities in reserve before deeper calls run sequentially. Default 8.
     */
    private static int deepSetting() {
        String v = System.getProperty("asyncplus.deep", "8");
        if (v.equals("auto")) {
            int cores = Runtime.getRuntime().availableProcessors();
            return 31 - Integer.numberOfLeadingZeros(Math.max(1, cores)) + 4;
        }
        return Integer.parseInt(v);
    }

    /**
     * {@code -Dasyncplus.minSplit=N}: a loop range with fewer than N iterations left is not split
     * for a hungry worker (batches tiny iterations into one task). Default 2.
     */
    static final int MIN_SPLIT = Math.max(2, Integer.getInteger("asyncplus.minSplit", 2));

    /**
     * {@code -Dasyncplus.checkNanos=N}: how much work a worker does between two looks for hungry
     * workers. The number of calls or loop iterations between looks adapts to it: one look per
     * iteration when iterations are slow (a hungry worker is fed within about one iteration, not
     * 32 of them), up to {@code asyncplus.maxCheckEvery} (default 1024) calls apart when they are
     * tiny (so looking stays nearly free). Default 1000 (1 µs).
     */
    static final long CHECK_NANOS = Long.getLong("asyncplus.checkNanos", 1_000L);
    static final int MAX_CHECK_EVERY = Integer.getInteger("asyncplus.maxCheckEvery", 1024);

    /**
     * {@code -Dasyncplus.multiSplit=false} turns off splitting a loop into one piece per hungry
     * worker at once (it then gives away half at a time, as before).
     */
    static final boolean MULTI_SPLIT = !"false".equals(System.getProperty("asyncplus.multiSplit"));

    /**
     * True when the current worker already holds {@link #DEEP} or more parallel opportunities that
     * nobody has asked for yet. Code generated by the compiler step then runs the original
     * sequential method: anything deeper than that would almost never be promoted, so paying for
     * its bookkeeping only slows the program down. A stolen task starts at depth 0 again.
     */
    public static boolean deep() {
        return Thread.currentThread() instanceof Worker w && isDeep(w);
    }

    /**
     * Deep calls still count down to the next check, so an idle worker never waits for a whole
     * sequential subtree to finish before an older opportunity is promoted for it.
     */
    private static boolean isDeep(Worker w) {
        int d = w.top - w.oldest;
        if (d < DEEP && (d < DEEP / 2 || weight(w) < DEEP)) {
            return false;
        }
        if (--w.countdown <= 0) {
            Policy p = policy;
            if (p != Policy.NONE) {
                check(w, p);
                return weight(w) >= DEEP;
            }
            w.countdown = CHECK_EVERY;
        }
        return true;
    }

    /**
     * How much parallelism the worker holds in reserve: one per unpromoted opportunity, two for
     * a running loop, which can be split again and again. Measured: binary recursion wants 8
     * frames in reserve, loops 4.
     */
    private static int weight(Worker w) {
        int top = w.top;
        int oldest = w.oldest;
        // the many calls made inside one loop body all ask at the same depth: answer from cache
        // (a heuristic; a different frame at the same depth may differ in kind, which is harmless)
        if (top == w.weightTop && oldest == w.weightOldest) {
            return w.weightValue;
        }
        int d = top - oldest;
        byte[] kind = w.kind;
        for (int i = oldest; i < top; i++) {
            if (kind[i] == 3) {
                d++;
            }
        }
        w.weightTop = top;
        w.weightOldest = oldest;
        w.weightValue = d;
        return d;
    }

    public static long sumLong(int lo, int hi, IntToLongFunction body) {
        if (!(Thread.currentThread() instanceof Worker w) || policy == Policy.EAGER || policy == Policy.SPLIT) {
            if (Thread.currentThread() instanceof Worker) {
                return sumSplit(lo, hi, body);
            }
            return run(() -> sumLong(lo, hi, body));
        }
        if (hi - lo <= 1) {
            return hi > lo ? body.applyAsLong(lo) : 0L;
        }
        if (isDeep(w)) {
            long acc = 0;
            for (int i = lo; i < hi; i++) {
                acc += body.applyAsLong(i);
            }
            return acc;
        }
        int slot = push(w, body);
        w.kind[slot] = 3;
        if (slot >= w.rangeHi.length) {
            w.rangeHi = java.util.Arrays.copyOf(w.rangeHi, w.latent.length);
            w.intArg = java.util.Arrays.copyOf(w.intArg, w.latent.length);
        }
        w.rangeHi[slot] = hi;
        Policy p = policy;
        long acc = 0;
        try {
            for (int i = lo; i < w.rangeHi[slot]; i++) {
                w.intArg[slot] = i + 1; // the iterations still to do start here
                if (p != Policy.NONE && --w.countdown <= 0) {
                    check(w, p);
                }
                acc += body.applyAsLong(i);
            }
        } catch (RuntimeException | Error e) {
            for (Job t = pop(w, slot); t != null; t = t.next) {
                if (w.pop() == null) {
                    w.join(t);
                }
            }
            throw e;
        }
        RuntimeException failed = null;
        Error fatal = null;
        for (Job t = pop(w, slot); t != null; t = t.next) {
            Job j = w.pop();
            if (j == t) {
                t.run(); // not stolen: run the half here
            } else if (j == null) {
                w.join(t);
            } else {
                throw new IllegalStateException("Par: deque out of order");
            }
            // keep draining the chain on failure, so no half is left behind on the deque
            try {
                @SuppressWarnings("unchecked")
                ValueJob<Long> lt = (ValueJob<Long>) t;
                acc += lt.get();
            } catch (RuntimeException e) {
                failed = failed == null ? e : failed;
            } catch (Error e) {
                fatal = fatal == null ? e : fatal;
            }
        }
        if (fatal != null) {
            throw fatal;
        }
        if (failed != null) {
            throw failed;
        }
        return acc;
    }

    private static long sumSplit(int lo, int hi, IntToLongFunction body) {
        if (hi - lo <= 0) {
            return 0;
        }
        if (hi - lo == 1) {
            return body.applyAsLong(lo);
        }
        int mid = (lo + hi) >>> 1;
        return bothLong(() -> sumSplit(lo, mid, body), () -> sumSplit(mid, hi, body), Long::sum);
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
        // promoted[top] is always null here: pop clears it. In recursive code the same
        // function object lands in the same slot again and again; skipping that store
        // saves a GC write barrier per call.
        if (w.latent[top] != b) {
            w.latent[top] = b;
        }
        if (top >= w.kind.length) {
            w.kind = java.util.Arrays.copyOf(w.kind, w.latent.length);
        }
        w.kind[top] = 0;
        w.top = top + 1;
        return top;
    }

    /** Latent opportunity "g(arg)" with an int argument: stores g (usually a constant) and the int. */
    private static int pushArg(Worker w, Object g, int arg) {
        int slot = push(w, g);
        if (slot >= w.intArg.length) {
            w.intArg = java.util.Arrays.copyOf(w.intArg, w.latent.length);
        }
        w.intArg[slot] = arg;
        w.kind[slot] = 1;
        return slot;
    }

    /** Latent opportunity "g(arg)" with an object argument. */
    private static int pushObj(Worker w, Object g, Object arg) {
        int slot = push(w, g);
        if (slot >= w.objArg.length) {
            w.objArg = java.util.Arrays.copyOf(w.objArg, w.latent.length);
        }
        if (w.objArg[slot] != arg) {
            w.objArg[slot] = arg;
        }
        w.kind[slot] = 2;
        return slot;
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

    /**
     * The countdown reached zero: adapt the next countdown so looks come about every
     * {@link #CHECK_NANOS} of work (shrinking at once after slow calls, at most doubling after
     * fast ones), then look for hungry workers.
     */
    private static void check(Worker w, Policy p) {
        long now = System.nanoTime();
        long dt = now - w.lastCheck;
        int every = w.checkEvery;
        long next = dt <= 0 ? 2L * every : (long) every * CHECK_NANOS / dt;
        every = (int) Math.max(1, Math.min(Math.min(next, 2L * every), MAX_CHECK_EVERY));
        w.checkEvery = every;
        w.countdown = every;
        w.lastCheck = now;
        maybePromote(w, p);
    }

    private static void maybePromote(Worker w, Policy p) {
        if (w.oldest >= w.top) {
            return;
        }
        int ways = 1;
        if (p == Policy.LAZY) {
            if (!w.queueEmpty()) {
                return;
            }
            int hungry = w.sched.hungry.get();
            if (hungry <= 0) {
                return;
            }
            ways = MULTI_SPLIT ? hungry : 1;
        } else {
            long now = System.nanoTime();
            if (now - w.lastBeat < heartbeatNanos) {
                return;
            }
            w.lastBeat = now;
        }
        promoteOldest(w, ways, false);
    }

    /**
     * Before the worker blocks (an expression waiting for I/O on a Par worker), turns every
     * latent opportunity it holds into a task, so other workers, or this one while it waits,
     * can run the rest of the program meanwhile.
     */
    static void promoteAll(Worker w) {
        int top = w.top;
        for (int i = 0; i < top; i++) {
            if (w.kind[i] == 3) {
                // every running loop, also one passed over as too short to split for a hungry
                // worker: its remaining iterations must not wait behind the blocked one
                int from = w.intArg[i];
                int to = w.rangeHi[i];
                if (to > from) {
                    giveAway(w, i, (IntToLongFunction) w.latent[i], from, to, Math.min(to - from, 4), false);
                }
            } else if (i >= w.oldest && w.promoted[i] == null) {
                w.oldest = i;
                if (!promoteOldest(w, 1, true)) {
                    return; // deque full
                }
            }
        }
        w.oldest = top;
    }

    /**
     * Turns the oldest latent opportunity into tasks on the worker's deque. A loop gives away its
     * iterations not yet started: split into {@code ways + 1} equal pieces when several workers
     * are hungry, the first of which it keeps; otherwise the upper half. Returns false if the
     * deque was full.
     */
    /**
     * Splits the loop range [from, to) of latent frame {@code i} into {@code parts} equal pieces
     * and pushes them as tasks, the last piece first; with {@code keepFirst} the first piece
     * stays with the loop itself. The loop's range shrinks to what it keeps.
     */
    private static void giveAway(Worker w, int i, IntToLongFunction body, int from, int to, int parts,
                                 boolean keepFirst) {
        int left = to - from;
        int keepTo = to;
        for (int k = parts - 1; k >= (keepFirst ? 1 : 0); k--) {
            int start = from + (int) ((long) left * k / parts);
            int end = keepTo;
            if (end - start <= 0) {
                continue;
            }
            Job job = new ValueJob<>(() -> sumLong(start, end, body));
            if (!w.push(job)) {
                return;
            }
            keepTo = start;
            w.rangeHi[i] = start;
            job.next = w.promoted[i];
            w.promoted[i] = job;
            TASKS.increment();
            w.sched.wakeOne(w.group);
        }
    }

    private static boolean promoteOldest(Worker w, int ways, boolean passLoop) {
        int i = w.oldest;
        Object b = w.latent[i];
        if (w.kind[i] == 3) {
            int from = w.intArg[i];
            int to = w.rangeHi[i];
            int left = to - from;
            IntToLongFunction body = (IntToLongFunction) b;
            if (passLoop) {
                // the worker is about to block: give away every iteration not yet started
                if (left > 0) {
                    giveAway(w, i, body, from, to, Math.min(left, 4), false);
                }
                w.oldest = i + 1;
                return true;
            }
            if (left < MIN_SPLIT) {
                w.oldest = i + 1; // nothing worth splitting left; deeper frames come next
                return true;
            }
            int pieces = Math.max(1, Math.min(ways, Math.min(w.sched.workers.length - 1, left / MIN_SPLIT - 1)));
            giveAway(w, i, body, from, to, pieces + 1, true);
            return true; // the loop stays the oldest opportunity while it can still be split
        }
        Job job;
        switch (w.kind[i]) {
            case 1 -> {
                IntToLongFunction g = (IntToLongFunction) b;
                int arg = w.intArg[i];
                job = new ValueJob<>(() -> g.applyAsLong(arg));
            }
            case 2 -> {
                @SuppressWarnings("unchecked")
                ToLongFunction<Object> g = (ToLongFunction<Object>) b;
                Object arg = w.objArg[i];
                job = new ValueJob<>(() -> g.applyAsLong(arg));
            }
            default -> job = b instanceof Supplier<?> s ? new ValueJob<>(s)
                    : new ValueJob<>(((LongSupplier) b)::getAsLong);
        }
        if (!w.push(job)) {
            return false;
        }
        w.oldest = i + 1;
        w.promoted[i] = job;
        TASKS.increment();
        w.sched.wakeOne(w.group);
        return true;
    }
}
