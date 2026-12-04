package io.asyncplus.fair.common;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Helper for the CompletableFuture style: runs a blocking call on an executor and returns
 * a future whose cancellation or exceptional completion (for example by orTimeout)
 * interrupts the running call. Plain supplyAsync cannot do this.
 */
public final class Cf {
    private Cf() {
    }

    public static <T> CompletableFuture<T> async(Callable<T> call, ExecutorService executor) {
        CompletableFuture<T> cf = new CompletableFuture<>();
        Future<?> task = executor.submit(() -> {
            try {
                cf.complete(call.call());
            } catch (Throwable t) {
                cf.completeExceptionally(t);
            }
        });
        cf.whenComplete((v, e) -> {
            if (e != null) {
                task.cancel(true);
            }
        });
        return cf;
    }
}
