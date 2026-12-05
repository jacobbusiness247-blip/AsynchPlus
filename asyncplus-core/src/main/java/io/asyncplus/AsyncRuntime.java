package io.asyncplus;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;

/**
 * The infrastructure that runs expressions. Developers never touch threads directly;
 * they can only swap the executors here (for example in tests).
 */
public final class AsyncRuntime {
    private static volatile ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    /**
     * CPU leaves run on the {@link Par} workers by default, the same threads as fine-grained
     * {@code Par} code and directly evaluated expressions. (A second pool of one thread per core
     * ran twice as many threads as cores when both were busy, and each leaf paid for a
     * ForkJoin task plus a cancel hook.) {@link #setCpuExecutor} still swaps in any executor.
     */
    private static volatile ExecutorService cpu;

    /** Max nesting of inline CPU leaves on one thread (each completion can trigger the next). */
    static final int MAX_INLINE_DEPTH = 32;

    /**
     * The current thread if it is a worker of the {@link Par} scheduler that runs CPU leaves,
     * with room to run a CPU leaf inline, otherwise null.
     */
    static Scheduler.Worker inlineWorker() {
        return cpu == null && Thread.currentThread() instanceof Scheduler.Worker w && w.sched == Par.scheduler()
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

    /** Executor for CPU-bound leaves (default: the {@link Par} workers). */
    public static ExecutorService cpu() {
        ExecutorService c = cpu;
        return c != null ? c : ParExecutor.INSTANCE;
    }

    static ScheduledExecutorService timers() {
        return TIMERS;
    }

    public static void setIoExecutor(ExecutorService executor) {
        io = executor;
    }

    /** Replaces the CPU executor; {@code null} goes back to the {@link Par} workers. */
    public static void setCpuExecutor(ExecutorService executor) {
        cpu = executor;
    }

    static Executor executor(boolean onCpu) {
        if (!onCpu) {
            return io;
        }
        ExecutorService c = cpu;
        return c != null ? c : ParExecutor.INSTANCE;
    }

    /** The {@link Par} workers as an executor service (shutdown is a no-op: they are shared). */
    static final class ParExecutor extends java.util.concurrent.AbstractExecutorService {
        static final ParExecutor INSTANCE = new ParExecutor();

        @Override
        public void execute(Runnable command) {
            Par.scheduler().execute(command);
        }

        @Override
        public void shutdown() {
        }

        @Override
        public java.util.List<Runnable> shutdownNow() {
            return java.util.List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) {
            return false;
        }
    }
}
