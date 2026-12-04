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
    private static volatile ExecutorService cpu = ForkJoinPool.commonPool();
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

    /** Executor for CPU-bound leaves (default: the common ForkJoin pool). */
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
