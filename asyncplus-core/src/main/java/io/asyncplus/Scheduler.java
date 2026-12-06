package io.asyncplus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SplittableRandom;
import java.lang.invoke.VarHandle;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/**
 * A work-stealing scheduler built for machines with many sockets and many cores.
 *
 * <ul>
 *   <li>Workers are split into groups that follow the machine's NUMA nodes
 *       ({@link Topology}); with {@code -Dasyncplus.pin=true} each worker is pinned to the
 *       CPUs of its node, so memory it allocates and touches stays local.</li>
 *   <li>Each worker owns a lock-free Chase-Lev deque ({@link WorkDeque}): the owner pushes
 *       and pops at the bottom, thieves take the oldest, biggest task from the top with one
 *       compare-and-set. A second deque holds independent jobs such as CPU leaves of
 *       expressions, so they share the workers with {@link Par} instead of a second pool.</li>
 *   <li>Stealing is hierarchical: a worker first tries victims in its own group, and only
 *       then workers on other nodes, so work and data move across sockets as little as
 *       possible.</li>
 *   <li>Hot per-worker fields are padded onto their own cache lines (no false sharing). At
 *       most half the workers spin looking for work at a time (as in Go's runtime); the rest
 *       sleep until a new task wakes one of them, preferring its own group. A worker waiting
 *       for a stolen task helps the thief first (leapfrogging).</li>
 * </ul>
 */
public final class Scheduler {
    final Worker[] workers;
    final Worker[][] groups;
    final Topology topology;
    private final ConcurrentLinkedQueue<Job> submissions = new ConcurrentLinkedQueue<>();
    /** Workers that are parked (or about to park). */
    final PaddedCounter idle = new PaddedCounter();
    /** Workers spinning in search of work; capped at half the workers. */
    final PaddedCounter spinners = new PaddedCounter();
    /** Workers looking for work (spinning or parked): the "someone is hungry" signal. */
    final PaddedCounter hungry = new PaddedCounter();
    /**
     * Idle back-off: a worker with nothing to do spins {@code asyncplus.spins} times (default
     * 200), then yields {@code asyncplus.yields} times (default 60), then parks. Lower values
     * burn less CPU while idle, at the cost of a slower wake-up.
     */
    static final int SPINS = Integer.getInteger("asyncplus.spins", 200);
    static final int YIELDS = Integer.getInteger("asyncplus.yields", 60);
    /**
     * {@code -Dasyncplus.spinShare=F}: at most this share of the workers spin looking for work
     * (default 0.5, as in Go's runtime), but never fewer than {@code asyncplus.minSpinners}
     * (default 8). Small machines therefore keep every idle worker spinning: measured at 4 cores,
     * capping them at 2 cost 15-20% on fine-grained recursion through slower wake-ups.
     */
    static final double SPIN_SHARE = Double.parseDouble(System.getProperty("asyncplus.spinShare", "0.5"));
    static final int MIN_SPINNERS = Integer.getInteger("asyncplus.minSpinners", 8);
    /**
     * {@code -Dasyncplus.joinSleep=true|false|auto}: whether a worker waiting for a stolen task
     * sleeps after a short spin (true) or keeps yielding (false). Auto (default): sleep on
     * machines with more than 8 workers, where idle yielding wasted cores in the 32-core runs;
     * keep yielding on small ones, where the wake-up latency costs more than it saves.
     */
    final boolean joinSleep;
    /** Safety net only: a sleeping worker is woken by the producer of new work. */
    static final long PARK_NANOS = 20_000_000L;
    /** Worker stack size: waits that help with other work nest on the stack. */
    static final long STACK_BYTES = Long.getLong("asyncplus.stackMb", 16L) << 20;
    private volatile boolean shutdown;

    public Scheduler(int nWorkers) {
        this(Topology.detect(nWorkers));
    }

    public Scheduler(Topology topology) {
        this.topology = topology;
        int g = topology.groups();
        groups = new Worker[g][];
        int total = 0;
        for (int i = 0; i < g; i++) {
            total += topology.workers(i);
        }
        workers = new Worker[total];
        String js = System.getProperty("asyncplus.joinSleep", "auto");
        joinSleep = js.equals("auto") ? total > 8 : Boolean.parseBoolean(js);
        boolean pin = Boolean.getBoolean("asyncplus.pin") && !topology.simulated();
        int k = 0;
        for (int i = 0; i < g; i++) {
            groups[i] = new Worker[topology.workers(i)];
            for (int j = 0; j < groups[i].length; j++) {
                Worker w = new Worker(this, k, i, pin ? topology.cpus.get(i) : null);
                groups[i][j] = w;
                workers[k++] = w;
            }
        }
        for (Worker w : workers) {
            w.start();
        }
    }

    public int parallelism() {
        return workers.length;
    }

    public Topology topology() {
        return topology;
    }

    public void shutdown() {
        shutdown = true;
        for (Worker w : workers) {
            LockSupport.unpark(w);
        }
    }

    /** Runs {@code body} on a worker and waits for its value. */
    <T> T invoke(Supplier<T> body) {
        ValueJob<T> job = new ValueJob<>(body);
        job.waiter = Thread.currentThread();
        submissions.add(job);
        wakeOne(0);
        // the job unparks its waiter when done; the timeout is only a safety net. (A 100 µs
        // timeout woke this thread 10,000 times a second, which cost 10% on a single core.)
        while (!job.done) {
            LockSupport.parkNanos(job, 10_000_000);
        }
        return job.get();
    }

    Job pollSubmission() {
        return submissions.poll();
    }

    /**
     * Called after new work was queued: wakes one sleeping worker, preferring {@code group},
     * unless a spinning worker will find the work anyway.
     */
    void wakeOne(int group) {
        VarHandle.fullFence(); // the push must be visible before idle is read (see Worker.doze)
        if (idle.get() == 0 || spinners.get() > 0) {
            return;
        }
        int n = workers.length;
        int start = groups[group][0].index;
        for (int i = 0; i < n; i++) {
            Worker w = workers[(start + i) % n];
            if (w.asleep.get() && w.asleep.compareAndSet(true, false)) {
                LockSupport.unpark(w);
                return;
            }
        }
    }

    /** Starts spinning if fewer than half the workers (at least one) already are. */
    boolean startSpinning() {
        int limit = Math.max(Math.min(workers.length, MIN_SPINNERS), (int) (workers.length * SPIN_SHARE));
        while (true) {
            int s = spinners.get();
            if (s >= limit) {
                return false;
            }
            if (spinners.cas(s, s + 1)) {
                return true;
            }
        }
    }

    /** Whether any job is queued anywhere (read by a worker just before it parks). */
    boolean anyWorkVisible() {
        if (!submissions.isEmpty()) {
            return true;
        }
        for (Worker w : workers) {
            if (!w.deque.isEmpty() || !w.async.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs an independent job on the workers: on the calling worker's own queue if it is one
     * of ours (cheap, and the data is warm), otherwise through the shared submission queue.
     */
    void execute(Runnable r) {
        Job j = new RunJob(r);
        if (Thread.currentThread() instanceof Worker w && w.sched == this && w.async.push(j)) {
            wakeOne(w.group);
            return;
        }
        submissions.add(j);
        wakeOne(0);
    }

    /** This scheduler as an {@link Executor} for independent jobs. */
    Executor executor() {
        return this::execute;
    }

    // ------------------------------------------------------------------ jobs

    abstract static class Job {
        volatile boolean done;
        /** Next job promoted from the same loop (Par.sumLong), newest first. Owner only. */
        Job next;
        volatile Thread waiter;
        /** The worker that stole this job, if one did (for leapfrogging). */
        volatile Worker thief;
        Throwable error;

        abstract void exec();

        final void run() {
            try {
                exec();
            } catch (Throwable t) {
                error = t;
            }
            done = true;
            Thread w = waiter;
            if (w != null) {
                LockSupport.unpark(w);
            }
        }

        final void rethrow() {
            if (error instanceof RuntimeException r) {
                throw r;
            }
            if (error instanceof Error e) {
                throw e;
            }
            if (error != null) {
                throw new AsyncException(error);
            }
        }
    }

    static final class RunJob extends Job {
        private final Runnable body;

        RunJob(Runnable body) {
            this.body = body;
        }

        @Override
        void exec() {
            body.run();
        }
    }

    static final class ValueJob<T> extends Job {
        private final Supplier<T> body;
        private T value;

        ValueJob(Supplier<T> body) {
            this.body = body;
        }

        @Override
        void exec() {
            value = body.get();
        }

        T get() {
            rethrow();
            return value;
        }
    }

    // ------------------------------------------------------------------ padding

    /** A counter alone on its cache line. */
    static final class PaddedCounter extends PadCounter {
        private final AtomicInteger v = new AtomicInteger();
        long z0, z1, z2, z3, z4, z5, z6, z7;

        int get() {
            return v.get();
        }

        void inc() {
            v.incrementAndGet();
        }

        void dec() {
            v.decrementAndGet();
        }

        boolean cas(int expect, int update) {
            return v.compareAndSet(expect, update);
        }
    }

    abstract static class PadCounter {
        long a0, a1, a2, a3, a4, a5, a6, a7;
    }

    abstract static class Pad0 extends Thread {
        long p00, p01, p02, p03, p04, p05, p06, p07, p08, p09, p10, p11, p12, p13, p14, p15;

        Pad0(String name) {
            super(null, null, name, STACK_BYTES);
        }
    }

    abstract static class Pad2 extends Pad0 {
        long r00, r01, r02, r03, r04, r05, r06, r07, r08, r09, r10, r11, r12, r13, r14, r15;

        Pad2(String name) {
            super(name);
        }
    }

    // ------------------------------------------------------------------ workers

    /** A worker thread: its deques, its latent-opportunity stack (used by {@link Par}) and its steal loop. */
    static final class Worker extends Pad2 {
        final Scheduler sched;
        final int index;
        final int group;
        private final int[] pinTo;
        /** Tasks promoted by {@link Par}: popped in strict LIFO order by the frames that made them. */
        final WorkDeque deque = new WorkDeque();
        /** Independent jobs (CPU leaves of expressions, continuations): run in any order. */
        final WorkDeque async = new WorkDeque();
        private final SplittableRandom rnd;
        /** True while parked; whoever flips it to false owes the worker an unpark. */
        final AtomicBoolean asleep = new AtomicBoolean();

        // latent opportunities (owner only)
        Object[] latent = new Object[64];
        Job[] promoted = new Job[64];
        byte[] kind = new byte[64];
        int[] intArg = new int[64];
        int[] rangeHi = new int[64];
        Object[] objArg = new Object[64];
        int top;
        int oldest;
        int countdown = 32;
        /** Calls between two looks for hungry workers; adapts to the cost of a call (Par.check). */
        int checkEvery = 32;
        long lastCheck;
        // last answer of Par.weight, for repeated calls at the same latent depth
        int weightTop = -1;
        int weightOldest = -1;
        int weightValue;
        long lastBeat = System.nanoTime();
        /** Nesting of CPU leaves run inline on this worker (expression continuations). */
        int inlineDepth;
        /** Nesting of waits during which this worker ran other jobs on its own stack. */
        int helpDepth;

        Worker(Scheduler sched, int index, int group, int[] pinTo) {
            super("asyncplus-worker-" + group + "-" + index);
            this.sched = sched;
            this.index = index;
            this.group = group;
            this.pinTo = pinTo;
            this.rnd = new SplittableRandom(index * 0x9E3779B97F4A7C15L + 1);
            setDaemon(true);
        }

        // ---- the Par deque ---------------------------------------------------

        /** Owner: pushes a job; false if the deque is full (the caller then runs it inline). */
        boolean push(Job j) {
            return deque.push(j);
        }

        /** Owner: pops the newest job, or null if thieves took everything. */
        Job pop() {
            return deque.pop();
        }

        boolean queueEmpty() {
            return deque.isEmpty();
        }

        // ---- stealing --------------------------------------------------------

        /** Own independent jobs first, then submissions, then the own group, then other groups. */
        Job findWork() {
            Job j = async.pop();
            if (j != null) {
                return j;
            }
            j = sched.pollSubmission();
            if (j != null) {
                return j;
            }
            Worker[] mine = sched.groups[group];
            if (mine.length > 1) {
                for (int i = 0; i < 2 * mine.length; i++) {
                    Worker v = mine[rnd.nextInt(mine.length)];
                    if (v != this && (j = v.stealFrom(this)) != null) {
                        return j;
                    }
                }
            }
            Worker[] all = sched.workers;
            if (sched.groups.length > 1) {
                for (int i = 0; i < all.length; i++) {
                    Worker v = all[rnd.nextInt(all.length)];
                    if (v.group != group && (j = v.stealFrom(this)) != null) {
                        return j;
                    }
                }
            }
            return null;
        }

        /** Takes a job from this worker for {@code thief}, recording who took it. */
        Job stealFrom(Worker thief) {
            Job j = deque.steal();
            if (j != null) {
                j.thief = thief;
                return j;
            }
            return async.steal();
        }

        /**
         * Waits for a job a thief took, running other work meanwhile. Leapfrogging (Wagner and
         * Calder 1993): the thief's deque holds the pieces of the very job we are waiting for,
         * so take work from it first; random work could be much longer than the job itself and
         * would keep this frame waiting after the job is done. After a short spin the worker
         * sleeps until the job completes or new work arrives, instead of yielding forever.
         */
        void join(Job j) {
            join(j, false, sched.joinSleep);
        }

        /**
         * {@link #join(Job)}; with {@code selfSteal} the worker may also take the oldest task of
         * its own deque, for a wait that is not for one of its own tasks (an expression waiting
         * for I/O). Taking from the top keeps the newer tasks in the order their frames pop them.
         * With {@code mayDoze} it sleeps once there is nothing to do: always when waiting for I/O,
         * whose completion needs a free core (virtual threads) more than this worker needs to spin.
         */
        void join(Job j, boolean selfSteal, boolean mayDoze) {
            // A worker waiting for a thief is hungry too: say so, or the workers still busy
            // will never promote work for it (with 2 workers this left one core spinning).
            int spins = 0;
            boolean isHungry = false;
            while (!j.done) {
                Job other = null;
                Worker thief = j.thief;
                if (thief != null) {
                    other = thief.deque.steal();
                    if (other != null) {
                        other.thief = this;
                    }
                }
                if (other == null && selfSteal) {
                    other = deque.steal();
                }
                if (other == null) {
                    other = findWork();
                }
                if (other != null) {
                    if (isHungry) {
                        sched.hungry.dec();
                        isHungry = false;
                    }
                    other.run();
                    spins = 0;
                    continue;
                }
                if (!isHungry) {
                    sched.hungry.inc();
                    isHungry = true;
                }
                if (++spins < SPINS) {
                    Thread.onSpinWait();
                } else if (spins < SPINS + YIELDS) {
                    Thread.yield();
                } else if (!mayDoze) {
                    Thread.yield();
                } else {
                    j.waiter = this;
                    doze(j);
                    spins = SPINS; // after a wake-up, yield a little before sleeping again
                }
            }
            if (isHungry) {
                sched.hungry.dec();
            }
        }

        /**
         * Drops the references a finished run left in the latent stack. Pushes skip rewriting a
         * slot that already holds the same object (it saves a write barrier per call), so slots
         * above the stack top keep the last closures pushed there, and with them whatever they
         * captured: in a sparse matrix multiply, the gigabyte-sized arrays of the previous
         * product, held until the slot is reused. Called when the worker runs out of work, with
         * its stack empty, so it costs nothing on the hot path.
         */
        void releaseLatent() {
            if (top == 0) {
                java.util.Arrays.fill(latent, null);
                java.util.Arrays.fill(objArg, null);
            }
        }

        /**
         * Parks until a producer wakes this worker for new work, {@code until} completes (if not
         * null), or a safety timeout passes. Before parking it looks once more for queued work, so
         * a job pushed just before the worker went to sleep cannot be missed: the producer pushes
         * and then reads {@code idle}, the worker raises {@code idle} and then reads the deques.
         */
        void doze(Job until) {
            asleep.set(true);
            sched.idle.inc();
            VarHandle.fullFence();
            if ((until == null || !until.done) && !sched.shutdown && !sched.anyWorkVisible()) {
                LockSupport.parkNanos(this, PARK_NANOS);
            }
            asleep.set(false);
            sched.idle.dec();
        }

        @Override
        public void run() {
            if (pinTo != null) {
                pin(pinTo);
            }
            int spins = 0;
            boolean isHungry = true;
            sched.hungry.inc();
            boolean spinning = sched.startSpinning();
            while (!sched.shutdown) {
                Job j = findWork();
                if (j != null) {
                    if (isHungry) {
                        sched.hungry.dec();
                        isHungry = false;
                    }
                    if (spinning) {
                        sched.spinners.dec();
                        spinning = false;
                    }
                    j.run();
                    spins = 0;
                    continue;
                }
                if (!isHungry) {
                    sched.hungry.inc();
                    isHungry = true;
                    releaseLatent();
                }
                if (!spinning && spins == 0) {
                    spinning = sched.startSpinning();
                }
                if (spinning && ++spins < SPINS) {
                    Thread.onSpinWait();
                } else if (spinning && spins < SPINS + YIELDS) {
                    Thread.yield();
                } else {
                    if (spinning) {
                        sched.spinners.dec();
                        spinning = false;
                    }
                    doze(null);
                    spins = 0;
                }
            }
            if (spinning) {
                sched.spinners.dec();
            }
        }

        /** Pins this thread to {@code cpus} with taskset (Linux; no native code needed). */
        private static void pin(int[] cpus) {
            try {
                String self = Files.readSymbolicLink(Path.of("/proc/thread-self")).toString();
                String tid = self.substring(self.lastIndexOf('/') + 1);
                new ProcessBuilder("taskset", "-cp", Topology.cpuList(cpus), tid)
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
            } catch (IOException | InterruptedException | RuntimeException e) {
                // pinning is an optimisation; run unpinned if it is not possible
            }
        }
    }

    /** The "someone may be idle" signal, read every few dozen calls by the LAZY policy. */
    boolean anyHungry() {
        return hungry.get() > 0;
    }
}
