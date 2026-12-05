package io.asyncplus;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * An AsyncPlus expression: a description of a computation that produces exactly one
 * value and then completes. This is the Java counterpart of the dissertation's
 * {@code BaseExpression} (Section 4.2.1).
 *
 * <p>Expressions are immutable and lazy. Nothing runs until {@link #run()} or
 * {@link #runAsync()} is called, and the same expression can be evaluated many times.
 * Operators such as {@link Async#par}, {@link Async#race} and {@link Async#plus}
 * combine expressions into larger expressions, so a program is an evaluation tree
 * and all threads, joins and cancellation are handled by the library.</p>
 *
 * @param <T> the type of the single value the expression produces
 */
public final class Expr<T> {

    /** How a node evaluates itself within a context. */
    @FunctionalInterface
    interface Node<T> {
        CompletableFuture<T> eval(Ctx ctx);
    }

    /**
     * Direct evaluation for pure CPU expressions (values, CPU leaves, combine, map, then, defer):
     * computes the value on the calling {@link Par} worker, with operands as {@link Par}
     * parallel opportunities instead of futures. An expression without one is evaluated the
     * normal way and waited for, so mixing in I/O, timers or races stays correct.
     */
    @FunctionalInterface
    interface Sync<T> {
        T get(Ctx ctx);
    }

    private final Node<T> node;
    private final ThrowingSupplier<T> leaf;
    private final boolean cpu;
    private final String label;
    private final Sync<T> sync;

    Expr(Node<T> node) {
        this(node, null, false, null, null);
    }

    Expr(Node<T> node, Sync<T> sync) {
        this(node, null, false, null, sync);
    }

    private Expr(Node<T> node, ThrowingSupplier<T> leaf, boolean cpu, String label, Sync<T> sync) {
        this.node = node;
        this.leaf = leaf;
        this.cpu = cpu;
        this.label = label;
        this.sync = sync;
    }

    static <T> Expr<T> leaf(ThrowingSupplier<T> supplier, boolean cpu) {
        Sync<T> sync = cpu ? ctx -> {
            try {
                return supplier.get();
            } catch (Exception e) {
                throw Eval.rethrow(e);
            }
        } : null;
        return new Expr<>(ctx -> Eval.runLeaf(ctx, supplier, cpu), supplier, cpu, null, sync);
    }

    boolean isSync() {
        return sync != null;
    }

    /** The value, computed directly when possible; otherwise evaluated and waited for. */
    T evalSync(Ctx ctx) {
        if (sync != null) {
            return sync.get(ctx);
        }
        CompletableFuture<T> f = eval(ctx);
        Par.awaitHelping(f); // on a Par worker: run other work, not block, while this completes
        try {
            return f.join();
        } catch (CompletionException | CancellationException e) {
            throw Eval.rethrow(e instanceof CompletionException && e.getCause() != null ? e.getCause() : e);
        }
    }

    /** The supplier if this expression is a CPU leaf, else null. */
    ThrowingSupplier<T> cpuLeaf() {
        return cpu ? leaf : null;
    }

    /** Evaluates this expression in a context; never throws, failures go into the future. */
    CompletableFuture<T> eval(Ctx ctx) {
        if (ctx.isCancelled()) {
            return CompletableFuture.failedFuture(new CancellationException("cancelled"));
        }
        try {
            CompletableFuture<T> f = node.eval(ctx);
            return f != null ? f : CompletableFuture.completedFuture(null);
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
    }

    // ------------------------------------------------------------------ running

    /**
     * On by default; {@code -Dasyncplus.exprDirect=false} turns it off. {@link #run()} evaluates
     * an expression program directly on the {@link Par} workers whenever its root can be
     * computed directly: values, CPU leaves and every operator that only combines values
     * ({@code combine}, {@code parList}, {@code sum}, {@code seq}, {@code ifThen}, {@code let},
     * {@code read}, {@code map}, {@code then}, {@code defer}, ...), with operands as {@code Par}
     * parallel opportunities instead of futures. Anything else inside (I/O leaves, timers,
     * races, limits) is evaluated the normal way and waited for without blocking the worker:
     * before waiting it hands its remaining opportunities to other workers, and it runs other
     * jobs until the value arrives, so independent I/O still overlaps.
     */
    static final boolean DIRECT = !"false".equals(System.getProperty("asyncplus.exprDirect"));

    /**
     * Evaluates the expression and waits for its value. Checked exceptions thrown by
     * leaves are rethrown wrapped in {@link AsyncException}; unchecked ones as they are.
     */
    public T run() {
        if (sync != null && DIRECT) {
            // a pure CPU expression: evaluate it directly on the Par workers
            Ctx root = Ctx.root();
            try {
                return Par.run(() -> evalSync(root));
            } finally {
                root.cancel(); // anything asynchronous inside it is stopped, as before
            }
        }
        CompletableFuture<T> f = runAsync();
        Par.awaitHelping(f); // called on a Par worker (for example inside a CPU leaf): help, do not block
        try {
            return f.get();
        } catch (InterruptedException e) {
            f.cancel(true);
            Thread.currentThread().interrupt();
            throw new AsyncException("interrupted while waiting for expression", e);
        } catch (ExecutionException e) {
            throw Eval.rethrow(e.getCause());
        }
    }

    /** Starts evaluating the expression and returns a future for its value. */
    public CompletableFuture<T> runAsync() {
        Ctx root = Ctx.root();
        CompletableFuture<T> out = new CompletableFuture<>();
        eval(root).whenComplete((v, e) -> {
            root.cancel(); // stop anything from this evaluation that is still running
            if (e == null) {
                out.complete(v);
            } else {
                out.completeExceptionally(Eval.unwrap(e));
            }
        });
        out.whenComplete((v, e) -> {
            if (out.isCancelled()) {
                root.cancel();
            }
        });
        return out;
    }

    // ------------------------------------------------------------------ fluent operators

    /** Runs a CPU-bound leaf on the CPU pool instead of a virtual thread. No effect on composite expressions. */
    public Expr<T> onCpu() {
        return leaf == null ? this : leaf(leaf, true);
    }

    /**
     * Makes this expression evaluate at most once per evaluation of the enclosing
     * program, however many times it is referenced. All references share the value,
     * like a variable assigned with {@code let}, but the value is computed on first use.
     * Use it for a result that several branches depend on (for example a user record).
     */
    public Expr<T> shared() {
        Object key = new Object();
        return new Expr<>(ctx -> {
            // one map operation decides the owner; the owner evaluates in the evaluation's
            // root context so that cancelling one reader does not cancel the shared value
            CompletableFuture<T> mine = new CompletableFuture<>();
            @SuppressWarnings("unchecked")
            CompletableFuture<T> prev = (CompletableFuture<T>) ctx.vars.shared().putIfAbsent(key, mine);
            if (prev != null) {
                return prev;
            }
            CompletableFuture<T> f = mine;
            {
                eval(ctx.evaluationRoot()).whenComplete((v, e) -> {
                    if (e == null) {
                        f.complete(v);
                    } else {
                        f.completeExceptionally(Eval.unwrap(e));
                    }
                });
            }
            return f;
        });
    }

    /** Applies a function to the value (the function should be cheap; use {@link #then} for heavy work). */
    public <R> Expr<R> map(Function<? super T, ? extends R> f) {
        return new Expr<>(ctx -> eval(ctx).thenApply(f), sync == null ? null : ctx -> f.apply(evalSync(ctx)));
    }

    /** Uses the value to choose the next expression, then evaluates it (sequential composition). */
    public <R> Expr<R> then(Function<? super T, Expr<R>> next) {
        return new Expr<>(ctx -> eval(ctx).thenCompose(v -> Eval.evalInlineIfLeaf(next.apply(v), ctx)),
                sync == null ? null : ctx -> next.apply(evalSync(ctx)).evalSync(ctx));
    }

    /** Evaluates this expression, discards its value, then evaluates {@code next}. */
    public <R> Expr<R> andThen(Expr<R> next) {
        return new Expr<>(ctx -> eval(ctx).thenCompose(v -> Eval.evalInlineIfLeaf(next, ctx)),
                sync == null ? null : ctx -> {
                    evalSync(ctx);
                    return next.evalSync(ctx);
                });
    }

    /** Concurrent pair operator {@code |~|}: whichever of the two produces a value first wins. */
    public Expr<T> race(Expr<T> other) {
        return Async.race(this, other);
    }

    /** Concurrent plus {@code |+|}: evaluates both operands in parallel and adds them. */
    public Expr<T> plus(Expr<T> other) {
        return Async.plus(this, other);
    }

    public Expr<T> minus(Expr<T> other) {
        return Async.minus(this, other);
    }

    public Expr<T> times(Expr<T> other) {
        return Async.times(this, other);
    }

    public Expr<T> div(Expr<T> other) {
        return Async.div(this, other);
    }

    /** Evaluates both expressions in parallel and returns the pair of results. */
    public <U> Expr<Pair<T, U>> par(Expr<U> other) {
        return Async.par(this, other);
    }

    /** Evaluates both expressions in parallel and combines their results. */
    public <U, R> Expr<R> combine(Expr<U> other, BiFunction<? super T, ? super U, ? extends R> f) {
        return Async.combine(this, other, f);
    }

    /** Fails with {@link AsyncTimeoutException} if no value arrives within {@code d}. */
    public Expr<T> timeout(Duration d) {
        Expr<T> deadline = Async.<T>sleep(d).andThen(
                Async.fail(new AsyncTimeoutException("timed out after " + d.toMillis() + " ms")));
        return Eval.raceList(List.of(this, deadline), true);
    }

    /** Returns {@code fallback} if no value arrives within {@code d}. */
    public Expr<T> timeout(Duration d, T fallback) {
        return Eval.raceList(List.of(this, Async.timer(d, fallback)), true);
    }

    /** Recovers from a failure with a value. */
    public Expr<T> recover(Function<Throwable, ? extends T> handler) {
        return Async.tryCatch(this, e -> Async.of(handler.apply(e)));
    }

    /** Recovers from a failure with another expression. */
    public Expr<T> orElse(Expr<T> fallback) {
        return Async.tryCatch(this, e -> fallback);
    }

    /** Retries the expression up to {@code attempts} times in total while it fails. */
    public Expr<T> retry(int attempts) {
        if (attempts <= 1) {
            return this;
        }
        return Async.tryCatch(this, e -> e instanceof CancellationException ? Async.fail(e) : retry(attempts - 1));
    }

    /** Fails with {@link AsyncException} if the value does not satisfy the predicate. */
    public Expr<T> ensure(Predicate<? super T> check, String message) {
        return map(v -> {
            if (!check.test(v)) {
                throw new AsyncException(message + ": " + v);
            }
            return v;
        });
    }

    /** Gives the expression a name for diagnostics. */
    public Expr<T> named(String name) {
        return new Expr<>(node, leaf, cpu, name, sync);
    }

    @Override
    public String toString() {
        return label != null ? "Expr(" + label + ")" : (leaf != null ? "Expr(leaf)" : "Expr");
    }

    static <T> CompletableFuture<T> failed(Throwable t) {
        return CompletableFuture.failedFuture(t instanceof CompletionException ? t.getCause() : t);
    }
}
