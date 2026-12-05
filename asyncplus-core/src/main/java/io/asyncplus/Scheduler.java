package io.asyncplus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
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
 *   <li>Each worker owns a deque (Cilk-5's THE protocol: the owner pushes and pops at the
 *       bottom without locking unless a thief races for the last task; thieves take the
 *       oldest, biggest task from the top).</li>
 *   <li>Stealing is hierarchical: a worker first tries victims in its own group, and only
 *       then workers on other nodes, so work and data move across sockets as little as
 *       possible.</li>
 *   <li>Hot per-worker fields are padded onto their own cache lines (no false sharing), and
 *       idle workers spin briefly, then park; a new task wakes one parked worker, preferring
 *       its own group.</li>
 * </ul>
 */
public final class Scheduler {
    final Worker[] workers;
    final Worker[][] groups;
    final Topology topology;
    private final ConcurrentLinkedQueue<Job> submissions = new ConcurrentLinkedQueue<>();
    @SuppressWarnings("unchecked")
    private final ConcurrentLinkedQueue<Worker>[] parked;
    final PaddedCounter idle = new PaddedCounter();
    /** Workers looking for work (spinning or parked): the "someone is hungry" signal. */
    final PaddedCounter hungry = new PaddedCounter();
    /**
     * Idle back-off: a worker with nothing to do spins {@code asyncplus.spins} times (default
     * 200), then yields {@code asyncplus.yields} times (default 60), then parks. Lower values
     * burn less CPU while idle, at the cost of a slower wake-up.
     */
    static final int SPINS = Integer.getInteger("asyncplus.spins", 200);
    static final int YIELDS = Integer.getInteger("asyncplus.yields", 60);
    private volatile boolean shutdown;

    public Scheduler(int nWorkers) {
        this(Topology.detect(nWorkers));
    }

    @SuppressWarnings("unchecked")
    public Scheduler(Topology topology) {
        this.topology = topology;
        int g = topology.groups();
        groups = new Worker[g][];
        parked = new ConcurrentLinkedQueue[g];
        int total = 0;
        for (int i = 0; i < g; i++) {
            total += topology.workers(i);
        }
        workers = new Worker[total];
        boolean pin = Boolean.getBoolean("asyncplus.pin") && !topology.simulated();
        int k = 0;
        for (int i = 0; i < g; i++) {
            groups[i] = new Worker[topology.workers(i)];
            parked[i] = new ConcurrentLinkedQueue<>();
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

    /** Wakes one parked worker, preferring {@code group}. */
    void wakeOne(int group) {
        if (idle.get() == 0) {
            return;
        }
        for (int i = 0; i < parked.length; i++) {
            Worker w = parked[(group + i) % parked.length].poll();
            if (w != null) {
                LockSupport.unpark(w);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ jobs

    abstract static class Job {
        volatile boolean done;
        /** Next job promoted from the same loop (Par.sumLong), newest first. Owner only. */
        Job next;
        volatile Thread waiter;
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
    }

    abstract static class PadCounter {
        long a0, a1, a2, a3, a4, a5, a6, a7;
    }

    abstract static class Pad0 extends Thread {
        long p00, p01, p02, p03, p04, p05, p06, p07, p08, p09, p10, p11, p12, p13, p14, p15;

        Pad0(String name) {
            super(name);
        }
    }

    abstract static class HeadField extends Pad0 {
        volatile int head;

        HeadField(String name) {
            super(name);
        }
    }

    abstract static class Pad1 extends HeadField {
        long q00, q01, q02, q03, q04, q05, q06, q07, q08, q09, q10, q11, q12, q13, q14, q15;

        Pad1(String name) {
            super(name);
        }
    }

    abstract static class TailField extends Pad1 {
        volatile int tail;

        TailField(String name) {
            super(name);
        }
    }

    abstract static class Pad2 extends TailField {
        long r00, r01, r02, r03, r04, r05, r06, r07, r08, r09, r10, r11, r12, r13, r14, r15;

        Pad2(String name) {
            super(name);
        }
    }

    // ------------------------------------------------------------------ workers

    /** A worker thread: its deque, its latent-opportunity stack (used by {@link Par}) and its steal loop. */
    static final class Worker extends Pad2 {
        private static final int CAPACITY = 1 << 12;
        private static final int MASK = CAPACITY - 1;

        final Scheduler sched;
        final int index;
        final int group;
        private final int[] pinTo;
        private final Job[] deque = new Job[CAPACITY];
        private final Object stealLock = new Object();
        private final SplittableRandom rnd;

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
        // last answer of Par.weight, for repeated calls at the same latent depth
        int weightTop = -1;
        int weightOldest = -1;
        int weightValue;
        long lastBeat = System.nanoTime();

        Worker(Scheduler sched, int index, int group, int[] pinTo) {
            super("asyncplus-worker-" + group + "-" + index);
            this.sched = sched;
            this.index = index;
            this.group = group;
            this.pinTo = pinTo;
            this.rnd = new SplittableRandom(index * 0x9E3779B97F4A7C15L + 1);
            setDaemon(true);
        }

        // ---- deque (THE protocol) --------------------------------------------

        /** Owner: pushes a job; false if the deque is full (the caller then runs it inline). */
        boolean push(Job j) {
            int t = tail;
            if (t - head >= CAPACITY - 1) {
                return false;
            }
            deque[t & MASK] = j;
            tail = t + 1;
            return true;
        }

        /** Owner: pops the newest job, or null if thieves took everything. */
        Job pop() {
            int t = tail - 1;
            tail = t;
            if (head > t) {
                tail = t + 1;
                synchronized (stealLock) {
                    tail = t;
                    if (head > t) {
                        tail = t + 1;
                        return null;
                    }
                }
            }
            Job j = deque[t & MASK];
            deque[t & MASK] = null;
            return j;
        }

        /** Thief: takes the oldest job, or null. */
        Job steal() {
            if (head >= tail) {
                return null;
            }
            synchronized (stealLock) {
                int h = head;
                head = h + 1;
                if (h + 1 > tail) {
                    head = h;
                    return null;
                }
                return deque[h & MASK];
            }
        }

        boolean queueEmpty() {
            return tail - head <= 0;
        }

        // ---- stealing --------------------------------------------------------

        /** Tries the own group first, then other groups. */
        Job findWork() {
            Job j = sched.pollSubmission();
            if (j != null) {
                return j;
            }
            Worker[] mine = sched.groups[group];
            if (mine.length > 1) {
                for (int i = 0; i < 2 * mine.length; i++) {
                    Worker v = mine[rnd.nextInt(mine.length)];
                    if (v != this && (j = v.steal()) != null) {
                        return j;
                    }
                }
            }
            Worker[] all = sched.workers;
            if (sched.groups.length > 1) {
                for (int i = 0; i < all.length; i++) {
                    Worker v = all[rnd.nextInt(all.length)];
                    if (v.group != group && (j = v.steal()) != null) {
                        return j;
                    }
                }
            }
            return null;
        }

        /** Waits for a job a thief took, running other work meanwhile. */
        void join(Job j) {
            // A worker waiting for a thief is hungry too: say so, or the workers still busy
            // will never promote work for it (with 2 workers this left one core spinning).
            int spins = 0;
            boolean isHungry = false;
            while (!j.done) {
                Job other = findWork();
                if (other != null) {
                    if (isHungry) {
                        sched.hungry.dec();
                        isHungry = false;
                    }
                    other.run();
                    spins = 0;
                } else {
                    if (!isHungry) {
                        sched.hungry.inc();
                        isHungry = true;
                    }
                    if (++spins < 256) {
                        Thread.onSpinWait();
                    } else {
                        Thread.yield();
                    }
                }
            }
            if (isHungry) {
                sched.hungry.dec();
            }
        }

        @Override
        public void run() {
            if (pinTo != null) {
                pin(pinTo);
            }
            int spins = 0;
            boolean isHungry = true;
            sched.hungry.inc();
            while (!sched.shutdown) {
                Job j = findWork();
                if (j != null) {
                    if (isHungry) {
                        sched.hungry.dec();
                        isHungry = false;
                    }
                    j.run();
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
                } else {
                    sched.idle.inc();
                    sched.parked[group].add(this);
                    LockSupport.parkNanos(this, TimeUnit.MICROSECONDS.toNanos(500));
                    sched.parked[group].remove(this);
                    sched.idle.dec();
                    spins = SPINS * 3 / 4;
                }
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
