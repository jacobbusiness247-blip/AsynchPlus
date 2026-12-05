package io.asyncplus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Evaluation machinery shared by the operators. Not part of the public API. */
final class Eval {
    private Eval() {
    }

    static Throwable unwrap(Throwable t) {
        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    static RuntimeException rethrow(Throwable t) {
        t = unwrap(t);
        if (t instanceof RuntimeException r) {
            return r;
        }
        if (t instanceof Error err) {
            throw err;
        }
        return new AsyncException(t);
    }

    // ------------------------------------------------------------------ direct evaluation

    /**
     * Direct evaluation of two operands as one {@link Par} opportunity, with the semantics of the
     * future-based path: if one side fails, the other is cancelled (an I/O leaf in it is
     * interrupted), and the first real failure is the one reported.
     */
    static <A, B, R> R both(Ctx ctx, Expr<A> a, Expr<B> b, java.util.function.BiFunction<? super A, ? super B, ? extends R> f) {
        Ctx c = ctx.child();
        AtomicReference<Throwable> err = new AtomicReference<>();
        try {
            return Par.both(() -> guarded(c, a, err), () -> guarded(c, b, err), f);
        } catch (RuntimeException | Error e) {
            throw firstFailure(err, e);
        } finally {
            c.release();
        }
    }

    /** Direct evaluation of all expressions in parallel, as one parallel loop over them. */
    static Object[] all(Ctx ctx, List<? extends Expr<?>> exprs) {
        int n = exprs.size();
        Object[] out = new Object[n];
        if (n == 0) {
            return out;
        }
        Ctx c = ctx.child();
        AtomicReference<Throwable> err = new AtomicReference<>();
        try {
            // a self-splitting loop: when workers are idle it is cut into one piece per idle
            // worker at once (Par.sumLong), instead of halving down a tree one level at a time
            Par.sumLong(0, n, i -> {
                out[i] = guarded(c, exprs.get(i), err);
                return 0L;
            });
        } catch (RuntimeException | Error e) {
            throw firstFailure(err, e);
        } finally {
            c.release();
        }
        return out;
    }

    private static <T> T guarded(Ctx c, Expr<T> e, AtomicReference<Throwable> err) {
        try {
            return e.evalSync(c);
        } catch (RuntimeException | Error t) {
            if (!(t instanceof CancellationException)) {
                err.compareAndSet(null, t);
            }
            c.cancel();
            throw t;
        }
    }

    private static RuntimeException firstFailure(AtomicReference<Throwable> err, Throwable thrown) {
        Throwable t = err.get();
        if (t == null) {
            t = thrown;
        }
        if (t instanceof Error x) {
            throw x;
        }
        return (RuntimeException) t;
    }

    /**
     * Evaluates {@code e}; if it is a CPU leaf and this thread is a CPU worker, runs it right
     * here instead of handing it to the pool (work-first: used for a continuation, which has
     * nothing else to do, and for the last child of a parallel list).
     */
    static <T> CompletableFuture<T> evalInlineIfLeaf(Expr<T> e, Ctx ctx) {
        ThrowingSupplier<T> leaf = e.cpuLeaf();
        Scheduler.Worker w;
        if (leaf == null || (w = AsyncRuntime.inlineWorker()) == null) {
            return e.eval(ctx);
        }
        if (ctx.isCancelled()) {
            return CompletableFuture.failedFuture(new CancellationException("cancelled"));
        }
        w.inlineDepth++;
        try {
            return CompletableFuture.completedFuture(leaf.get());
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        } finally {
            w.inlineDepth--;
            Thread.interrupted();
        }
    }

    /**
     * Runs a CPU leaf as a job on the CPU executor (the {@link Par} workers by default). A CPU
     * leaf registers no cancel hook: cancellation is checked when the job starts, and a leaf
     * that is already running finishes (CPU code does not react to interrupts anyway). The hook
     * was most of a small leaf's cost, and all leaves of one evaluation contended on it.
     */
    static <T> CompletableFuture<T> runCpuLeaf(Ctx ctx, ThrowingSupplier<T> supplier) {
        CompletableFuture<T> f = new CompletableFuture<>();
        Runnable task = () -> {
            if (ctx.isCancelled()) {
                f.completeExceptionally(new CancellationException("cancelled"));
                return;
            }
            try {
                f.complete(supplier.get());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            } finally {
                Thread.interrupted(); // never leak an interrupt into a pooled thread
            }
        };
        try {
            AsyncRuntime.executor(true).execute(task);
        } catch (RejectedExecutionException e) {
            f.completeExceptionally(e);
        }
        return f;
    }

    /** Runs a leaf on an executor; cancelling the context interrupts the running leaf. */
    static <T> CompletableFuture<T> runLeaf(Ctx ctx, ThrowingSupplier<T> supplier, boolean onCpu) {
        if (onCpu) {
            return runCpuLeaf(ctx, supplier);
        }
        CompletableFuture<T> f = new CompletableFuture<>();
        AtomicReference<Thread> runner = new AtomicReference<>();
        Object lock = new Object();
        Runnable hook = () -> {
            synchronized (lock) {
                Thread t = runner.get();
                if (t != null) {
                    t.interrupt();
                }
            }
            f.completeExceptionally(new CancellationException("cancelled"));
        };
        Runnable task = () -> {
            if (f.isDone()) {
                return;
            }
            runner.set(Thread.currentThread());
            try {
                f.complete(supplier.get());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            } finally {
                synchronized (lock) {
                    runner.set(null);
                }
                Thread.interrupted(); // never leak an interrupt into a pooled thread
            }
        };
        ctx.onCancel(hook);
        f.whenComplete((v, e) -> ctx.removeOnCancel(hook));
        Executor executor = AsyncRuntime.executor(onCpu);
        try {
            executor.execute(task);
        } catch (RejectedExecutionException e) {
            f.completeExceptionally(e);
        }
        return f;
    }

    /** Completes with {@code value} after {@code millis}, without holding a thread. */
    static <T> CompletableFuture<T> timer(Ctx ctx, long nanos, T value) {
        CompletableFuture<T> f = new CompletableFuture<>();
        ScheduledFuture<?> sf = AsyncRuntime.timers().schedule(() -> f.complete(value), nanos, TimeUnit.NANOSECONDS);
        Runnable hook = () -> {
            sf.cancel(false);
            f.completeExceptionally(new CancellationException("cancelled"));
        };
        ctx.onCancel(hook);
        f.whenComplete((v, e) -> ctx.removeOnCancel(hook));
        return f;
    }

    /**
     * Evaluates all expressions in parallel and returns their values in order.
     * If one fails, the others are cancelled and the failure is returned.
     */
    static <T> CompletableFuture<List<T>> parList(Ctx ctx, List<? extends Expr<? extends T>> exprs) {
        int n = exprs.size();
        if (n == 0) {
            return CompletableFuture.completedFuture(List.of());
        }
        Ctx c = ctx.child();
        Object[] results = new Object[n];
        AtomicInteger remaining = new AtomicInteger(n);
        CompletableFuture<List<T>> out = new CompletableFuture<>();
        for (int i = 0; i < n; i++) {
            int idx = i;
            Expr<? extends T> x = exprs.get(i);
            (i == n - 1 ? evalInlineIfLeaf(x, c) : x.eval(c)).whenComplete((v, e) -> {
                if (e != null) {
                    if (out.completeExceptionally(unwrap(e))) {
                        c.cancel();
                    }
                } else {
                    results[idx] = v;
                    if (remaining.decrementAndGet() == 0) {
                        @SuppressWarnings("unchecked")
                        List<T> list = (List<T>) Arrays.asList(results);
                        out.complete(list);
                        c.release();
                    }
                }
            });
        }
        return out;
    }

    /**
     * Evaluates all expressions concurrently and returns the first result; the losers
     * are cancelled. With {@code firstSettled} the first completion wins even if it is a
     * failure; otherwise the first success wins and the race fails only if all fail.
     */
    static <T> Expr<T> raceList(List<? extends Expr<? extends T>> exprs, boolean firstSettled) {
        if (exprs.isEmpty()) {
            throw new IllegalArgumentException("race needs at least one expression");
        }
        List<Expr<? extends T>> list = new ArrayList<>(exprs);
        return new Expr<>(ctx -> {
            int n = list.size();
            CompletableFuture<T> out = new CompletableFuture<>();
            Ctx[] kids = new Ctx[n];
            for (int i = 0; i < n; i++) {
                kids[i] = ctx.child();
            }
            AtomicInteger failures = new AtomicInteger();
            AtomicReference<Throwable> firstError = new AtomicReference<>();
            out.whenComplete((v, e) -> {
                for (Ctx k : kids) {
                    k.cancel();
                }
            });
            for (int i = 0; i < n && !out.isDone(); i++) {
                list.get(i).eval(kids[i]).whenComplete((v, e) -> {
                    if (e == null) {
                        out.complete(v);
                    } else {
                        Throwable err = unwrap(e);
                        if (out.isDone()) {
                            return;
                        }
                        if (firstSettled) {
                            out.completeExceptionally(err);
                            return;
                        }
                        if (!(err instanceof CancellationException)) {
                            firstError.compareAndSet(null, err);
                        }
                        if (failures.incrementAndGet() == n) {
                            Throwable first = firstError.get();
                            out.completeExceptionally(first != null ? first : err);
                        }
                    }
                });
            }
            return out;
        });
    }
}
