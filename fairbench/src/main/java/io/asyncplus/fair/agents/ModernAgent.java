package io.asyncplus.fair.agents;

import io.asyncplus.fair.common.Http;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Modern (futures): CompletableFuture pipelines on virtual threads, orTimeout for
 * timeouts, a delayed executor for the hedge, and a semaphore for the model limit. Calls
 * are started with Cf.async so that cancellation and timeouts interrupt them.
 */
public final class ModernAgent implements Agent {
    private static final ExecutorService VT = Executors.newVirtualThreadPerTaskExecutor();
    private static final Semaphore MODEL = new Semaphore(MODEL_CONCURRENCY);

    @Override
    public String answer(AgentWorld w, int q) {
        List<CompletableFuture<?>> started = new ArrayList<>();
        CompletableFuture<String> whole = async(started, () -> model(() -> w.plan(q)))
                .thenCompose(plan -> {
                    List<CompletableFuture<String>> sums = new ArrayList<>();
                    for (String t : plan.split(",")) {
                        sums.add(tool(w, t, q, started, 2)
                                .thenCompose(r -> async(started, () -> model(() -> w.summarize(r)))));
                    }
                    return CompletableFuture.allOf(sums.toArray(CompletableFuture[]::new))
                            .thenApply(v -> {
                                StringBuilder sb = new StringBuilder();
                                sums.forEach(s -> sb.append(s.join()).append(';'));
                                return sb.toString();
                            });
                })
                .thenCompose(sums -> hedged(w, q, started).thenApply(a -> a + "|" + sums))
                .completeOnTimeout("timeout", DEADLINE_MS, TimeUnit.MILLISECONDS);
        try {
            return whole.join();
        } finally {
            synchronized (started) {
                started.forEach(f -> f.cancel(true)); // interrupts calls still running
            }
        }
    }

    private CompletableFuture<String> tool(AgentWorld w, String t, int q, List<CompletableFuture<?>> started, int attempts) {
        return async(started, () -> w.tool(t, q))
                .orTimeout(TOOL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionallyCompose(e -> attempts > 1 ? tool(w, t, q, started, attempts - 1)
                        : CompletableFuture.completedFuture("n/a"));
    }

    private CompletableFuture<String> hedged(AgentWorld w, int q, List<CompletableFuture<?>> started) {
        CompletableFuture<String> primary = async(started, () -> model(() -> w.answer(q, false)));
        CompletableFuture<String> backup = new CompletableFuture<>();
        CompletableFuture.delayedExecutor(HEDGE_MS, TimeUnit.MILLISECONDS, VT).execute(() -> {
            if (!primary.isDone()) {
                async(started, () -> model(() -> w.answer(q, true))).whenComplete((v, e) -> {
                    if (e == null) {
                        backup.complete(v);
                    } else {
                        backup.completeExceptionally(e);
                    }
                });
            }
        });
        synchronized (started) {
            started.add(backup);
        }
        return primary.applyToEither(backup, a -> a).whenComplete((v, e) -> {
            primary.cancel(true);
            backup.cancel(true);
        });
    }

    interface Call {
        String run() throws Exception;
    }

    private static <T> CompletableFuture<T> async(List<CompletableFuture<?>> started, Call0<T> c) {
        CompletableFuture<T> f = io.asyncplus.fair.common.Cf.async(c::run, VT);
        synchronized (started) {
            started.add(f);
        }
        return f;
    }

    interface Call0<T> {
        T run() throws Exception;
    }

    private static String model(Call c) throws Exception {
        MODEL.acquire();
        try {
            while (true) {
                try {
                    return c.run();
                } catch (Http.HttpError e) {
                    if (e.status != 429) {
                        throw e;
                    }
                    Thread.sleep(20);
                }
            }
        } finally {
            MODEL.release();
        }
    }
}
