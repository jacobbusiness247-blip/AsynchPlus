package io.asyncplus;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;

/**
 * The infrastructure that runs expressions. Developers never touch threads directly;
 * they can only swap the executors here (for example in tests).
 */
public final class AsyncRuntime {
    private static volatile ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    /**
     * CPU leaves run on a dedicated pool with one worker per available processor. (The JDK's
     * common pool keeps one processor back for the calling thread, so with it AsyncPlus used
     * only 3 of 4 cores while the caller sat blocked waiting for the result.)
     */
    private static volatile ExecutorService cpu = new ForkJoinPool(Runtime.getRuntime().availableProcessors(),
            CpuWorker::new, null, true);

    /** A CPU pool worker; tracks how deeply CPU leaves are running inline on it. */
    static final class CpuWorker extends java.util.concurrent.ForkJoinWorkerThread {
        int inlineDepth;

        CpuWorker(ForkJoinPool pool) {
            super(pool);
        }
    }

    /** Max nesting of inline CPU leaves on one thread (each completion can trigger the next). */
    static final int MAX_INLINE_DEPTH = 32;

    /**
     * The current thread if it is a worker of the current CPU pool with room to run a CPU
     * leaf inline, otherwise null.
     */
    static CpuWorker inlineWorker() {
        return Thread.currentThread() instanceof CpuWorker w && w.getPool() == cpu
                && w.inlineDepth < MAX_INLINE_DEPTH ? w : null;
    }
    private static final ScheduledExecutorService TIMERS = newTimers();

    private AsyncRuntime() {
    }

    private static ScheduledExecutorService newTimers() {
        ScheduledThreadPoolExecutor s = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "asyncplus-timer");
            t.setDaemon(true);
            return t;
        });
        s.setRemoveOnCancelPolicy(true);
        return s;
    }

    /** Executor for blocking leaves (default: one virtual thread per leaf). */
    public static ExecutorService io() {
        return io;
    }

    /** Executor for CPU-bound leaves (default: a ForkJoin pool with one worker per processor). */
    public static ExecutorService cpu() {
        return cpu;
    }

    static ScheduledExecutorService timers() {
        return TIMERS;
    }

    public static void setIoExecutor(ExecutorService executor) {
        io = executor;
    }

    public static void setCpuExecutor(ExecutorService executor) {
        cpu = executor;
    }

    static Executor executor(boolean onCpu) {
        return onCpu ? cpu : io;
    }
}
