package io.asyncplus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The AsyncPlus operators. Each operator takes expressions and returns an expression,
 * following the operators defined in Chapter 4 of the dissertation:
 *
 * <ul>
 *   <li>{@link #of} / {@link #call} - Literal Expression and leaves</li>
 *   <li>{@link #seq} - Sequential Pair Expression</li>
 *   <li>{@link #par} - Parallel Pair Expression</li>
 *   <li>{@link #race} - Concurrent Pair Expression (operator {@code |~|})</li>
 *   <li>{@link #seqList} - Sequential List Expression</li>
 *   <li>{@link #ifThen} - If Expression</li>
 *   <li>{@link #eq} - Equal Expression</li>
 *   <li>{@link #first} / {@link #second} - Get First / Get Second Expression</li>
 *   <li>{@link #plus} - Plus Expression (operator {@code |+|})</li>
 *   <li>{@link #let} / {@link #read} - Let Expression and Read Memory Expression</li>
 * </ul>
 *
 * plus the operators the dissertation lists as future work: arithmetic and boolean
 * operators, comparison, Parallel List, Concurrent List, For Each, While, Switch and
 * Try Catch.
 */
public final class Async {
    private Async() {
    }

    // =================================================================== leaves

    /** Literal Expression: produces {@code value} without running any task. */
    public static <T> Expr<T> of(T value) {
        return new Expr<>(ctx -> CompletableFuture.completedFuture(value), ctx -> value);
    }

    /** A leaf that runs {@code supplier} on a virtual thread (blocking calls are fine). */
    public static <T> Expr<T> call(ThrowingSupplier<T> supplier) {
        return Expr.leaf(supplier, false);
    }

    /** A CPU-bound leaf that runs on the CPU pool. */
    public static <T> Expr<T> compute(ThrowingSupplier<T> supplier) {
        return Expr.leaf(supplier, true);
    }

    /** A leaf that runs a side effect and produces {@code null}. */
    public static Expr<Void> action(ThrowingRunnable action) {
        return Expr.leaf(() -> {
            action.run();
            return null;
        }, false);
    }

    /** An expression that fails with {@code error}. */
    public static <T> Expr<T> fail(Throwable error) {
        return new Expr<>(ctx -> CompletableFuture.failedFuture(error));
    }

    /** Builds the expression only when it is evaluated (for recursive or large trees). */
    public static <T> Expr<T> defer(Supplier<Expr<T>> builder) {
        return new Expr<>(ctx -> builder.get().eval(ctx), ctx -> builder.get().evalSync(ctx));
    }

    /** Timer: produces {@code value} after {@code delay}, without holding a thread. */
    public static <T> Expr<T> timer(Duration delay, T value) {
        long nanos = delay.toNanos();
        return new Expr<>(ctx -> Eval.timer(ctx, nanos, value));
    }

    /** Completes with {@code null} after {@code delay}. */
    public static <T> Expr<T> sleep(Duration delay) {
        return timer(delay, null);
    }

    // =================================================================== pair operators

    /** Sequential Pair Expression: evaluates {@code a}, then {@code b}, and returns both values. */
    public static <A, B> Expr<Pair<A, B>> seq(Expr<A> a, Expr<B> b) {
        return new Expr<>(ctx -> a.eval(ctx).thenCompose(x -> b.eval(ctx).thenApply(y -> Pair.of(x, y))),
                anySync(a, b) ? ctx -> {
                    A x = a.evalSync(ctx);
                    return Pair.of(x, b.evalSync(ctx));
                } : null);
    }

    /** Whether direct evaluation pays off: at least one operand can be computed directly. */
    private static boolean anySync(Expr<?>... exprs) {
        for (Expr<?> e : exprs) {
            if (e.isSync()) {
                return true;
            }
        }
        return false;
    }

    private static boolean anySync(List<? extends Expr<?>> exprs) {
        for (Expr<?> e : exprs) {
            if (e.isSync()) {
                return true;
            }
        }
        return false;
    }

    /** Parallel Pair Expression: evaluates {@code a} and {@code b} in parallel and returns both values. */
    public static <A, B> Expr<Pair<A, B>> par(Expr<A> a, Expr<B> b) {
        return combine(a, b, Pair::of);
    }

    /** Evaluates {@code a} and {@code b} in parallel and combines their values with {@code f}. */
    @SuppressWarnings("unchecked")
    public static <A, B, R> Expr<R> combine(Expr<A> a, Expr<B> b, BiFunction<? super A, ? super B, ? extends R> f) {
        return new Expr<>(ctx -> Eval.<Object>parList(ctx, List.of(a, b))
                .thenApply(l -> f.apply((A) l.get(0), (B) l.get(1))),
                a.isSync() || b.isSync() ? ctx -> Eval.both(ctx, a, b, f) : null);
    }

    @FunctionalInterface
    public interface Fn3<A, B, C, R> {
        R apply(A a, B b, C c);
    }

    @FunctionalInterface
    public interface Fn4<A, B, C, D, R> {
        R apply(A a, B b, C c, D d);
    }

    @FunctionalInterface
    public interface Fn5<A, B, C, D, E, R> {
        R apply(A a, B b, C c, D d, E e);
    }

    @FunctionalInterface
    public interface Fn6<A, B, C, D, E, F, R> {
        R apply(A a, B b, C c, D d, E e, F f);
    }

    /** Evaluates three expressions in parallel and combines their values. */
    @SuppressWarnings("unchecked")
    public static <A, B, C, R> Expr<R> combine(Expr<A> a, Expr<B> b, Expr<C> c, Fn3<A, B, C, R> fn) {
        List<Expr<?>> all = List.of(a, b, c);
        return new Expr<>(ctx -> Eval.<Object>parList(ctx, List.of(a, b, c))
                .thenApply(l -> fn.apply((A) l.get(0), (B) l.get(1), (C) l.get(2))),
                anySync(all) ? ctx -> {
                    Object[] v = Eval.all(ctx, all);
                    return fn.apply((A) v[0], (B) v[1], (C) v[2]);
                } : null);
    }

    /** Evaluates four expressions in parallel and combines their values. */
    @SuppressWarnings("unchecked")
    public static <A, B, C, D, R> Expr<R> combine(Expr<A> a, Expr<B> b, Expr<C> c, Expr<D> d,
                                                  Fn4<A, B, C, D, R> fn) {
        List<Expr<?>> all = List.of(a, b, c, d);
        return new Expr<>(ctx -> Eval.<Object>parList(ctx, List.of(a, b, c, d))
                .thenApply(l -> fn.apply((A) l.get(0), (B) l.get(1), (C) l.get(2), (D) l.get(3))),
                anySync(all) ? ctx -> {
                    Object[] v = Eval.all(ctx, all);
                    return fn.apply((A) v[0], (B) v[1], (C) v[2], (D) v[3]);
                } : null);
    }

    /** Evaluates five expressions in parallel and combines their values. */
    @SuppressWarnings("unchecked")
    public static <A, B, C, D, E, R> Expr<R> combine(Expr<A> a, Expr<B> b, Expr<C> c, Expr<D> d, Expr<E> e,
                                                     Fn5<A, B, C, D, E, R> fn) {
        List<Expr<?>> all = List.of(a, b, c, d, e);
        return new Expr<>(ctx -> Eval.<Object>parList(ctx, List.of(a, b, c, d, e))
                .thenApply(l -> fn.apply((A) l.get(0), (B) l.get(1), (C) l.get(2), (D) l.get(3), (E) l.get(4))),
                anySync(all) ? ctx -> {
                    Object[] v = Eval.all(ctx, all);
                    return fn.apply((A) v[0], (B) v[1], (C) v[2], (D) v[3], (E) v[4]);
                } : null);
    }

    /** Evaluates six expressions in parallel and combines their values. */
    @SuppressWarnings("unchecked")
    public static <A, B, C, D, E, F, R> Expr<R> combine(Expr<A> a, Expr<B> b, Expr<C> c, Expr<D> d, Expr<E> e,
                                                        Expr<F> f, Fn6<A, B, C, D, E, F, R> fn) {
        List<Expr<?>> all = List.of(a, b, c, d, e, f);
        return new Expr<>(ctx -> Eval.<Object>parList(ctx, List.of(a, b, c, d, e, f))
                .thenApply(l -> fn.apply((A) l.get(0), (B) l.get(1), (C) l.get(2), (D) l.get(3), (E) l.get(4),
                        (F) l.get(5))),
                anySync(all) ? ctx -> {
                    Object[] v = Eval.all(ctx, all);
                    return fn.apply((A) v[0], (B) v[1], (C) v[2], (D) v[3], (E) v[4], (F) v[5]);
                } : null);
    }

    /**
     * Concurrent Pair Expression (operator {@code |~|}): evaluates both expressions
     * concurrently and returns the value of the one that produces a value first.
     * The other branch is cancelled. Fails only if both branches fail.
     */
    public static <T> Expr<T> race(Expr<? extends T> a, Expr<? extends T> b) {
        return Eval.raceList(List.of(a, b), false);
    }

    /** Get First Expression. */
    public static <A, B> Expr<A> first(Expr<Pair<A, B>> pair) {
        return pair.map(Pair::first);
    }

    /** Get Second Expression. */
    public static <A, B> Expr<B> second(Expr<Pair<A, B>> pair) {
        return pair.map(Pair::second);
    }

    // =================================================================== list operators

    /** Sequential List Expression: evaluates the steps in order and returns the value of {@code last}. */
    public static <T> Expr<T> seqList(List<? extends Expr<?>> steps, Expr<T> last) {
        List<Expr<?>> all = new ArrayList<>(steps);
        return new Expr<>(ctx -> {
            CompletableFuture<?> f = CompletableFuture.completedFuture(null);
            for (Expr<?> step : all) {
                f = f.thenCompose(v -> step.eval(ctx));
            }
            return f.thenCompose(v -> last.eval(ctx));
        }, anySync(all) || last.isSync() ? ctx -> {
            for (Expr<?> step : all) {
                step.evalSync(ctx);
            }
            return last.evalSync(ctx);
        } : null);
    }

    public static <T> Expr<T> seqList(Expr<?> s1, Expr<T> last) {
        return seqList(List.of(s1), last);
    }

    public static <T> Expr<T> seqList(Expr<?> s1, Expr<?> s2, Expr<T> last) {
        return seqList(List.of(s1, s2), last);
    }

    public static <T> Expr<T> seqList(Expr<?> s1, Expr<?> s2, Expr<?> s3, Expr<T> last) {
        return seqList(List.of(s1, s2, s3), last);
    }

    /** Evaluates the expressions one after another and returns all values in order. */
    public static <T> Expr<List<T>> seqAll(List<? extends Expr<? extends T>> exprs) {
        List<Expr<? extends T>> all = new ArrayList<>(exprs);
        return new Expr<>(ctx -> {
            List<T> out = new ArrayList<>(all.size());
            CompletableFuture<Void> f = CompletableFuture.completedFuture(null);
            for (Expr<? extends T> e : all) {
                f = f.thenCompose(v -> e.eval(ctx)).thenAccept(out::add);
            }
            return f.thenApply(v -> out);
        }, anySync(all) ? ctx -> {
            List<T> out = new ArrayList<>(all.size());
            for (Expr<? extends T> e : all) {
                out.add(e.evalSync(ctx));
            }
            return out;
        } : null);
    }

    /** Parallel List Expression: evaluates all expressions in parallel and returns all values in order. */
    public static <T> Expr<List<T>> parList(List<? extends Expr<? extends T>> exprs) {
        List<Expr<? extends T>> all = new ArrayList<>(exprs);
        return new Expr<>(ctx -> Eval.parList(ctx, all), anySync(all) ? ctx -> {
            @SuppressWarnings("unchecked")
            List<T> l = (List<T>) Arrays.asList(Eval.all(ctx, all));
            return l;
        } : null);
    }

    @SafeVarargs
    public static <T> Expr<List<T>> parList(Expr<? extends T>... exprs) {
        return parList(Arrays.asList(exprs));
    }

    /** Concurrent List Expression: the first value produced by any of the expressions wins. */
    public static <T> Expr<T> raceList(List<? extends Expr<? extends T>> exprs) {
        return Eval.raceList(exprs, false);
    }

    @SafeVarargs
    public static <T> Expr<T> raceList(Expr<? extends T>... exprs) {
        return raceList(Arrays.asList(exprs));
    }

    /**
     * Hedged request: starts {@code exprs.get(0)}, and if no value has arrived after
     * {@code delay}, also starts the next one, and so on. The first value wins and the
     * rest are cancelled.
     */
    public static <T> Expr<T> hedge(Duration delay, List<? extends Expr<? extends T>> exprs) {
        List<Expr<? extends T>> staggered = new ArrayList<>(exprs.size());
        for (int i = 0; i < exprs.size(); i++) {
            Expr<? extends T> e = exprs.get(i);
            staggered.add(i == 0 ? e : Async.<Object>sleep(delay.multipliedBy(i)).andThen(e));
        }
        return Eval.raceList(staggered, false);
    }

    /** For Each: applies {@code f} to every item in parallel and returns the values in order. */
    public static <I, R> Expr<List<R>> forEach(Collection<? extends I> items, Function<? super I, Expr<R>> f) {
        List<I> list = new ArrayList<>(items);
        return defer(() -> {
            List<Expr<R>> exprs = new ArrayList<>(list.size());
            for (I item : list) {
                exprs.add(defer(() -> f.apply(item)));
            }
            return parList(exprs);
        });
    }

    /**
     * For Each with a concurrency limit: at most {@code maxConcurrency} items are being
     * evaluated at any time. Values are returned in item order.
     */
    public static <I, R> Expr<List<R>> forEach(Collection<? extends I> items, int maxConcurrency,
                                               Function<? super I, Expr<R>> f) {
        if (maxConcurrency < 1) {
            throw new IllegalArgumentException("maxConcurrency must be at least 1");
        }
        List<I> list = new ArrayList<>(items);
        return new Expr<>(ctx -> {
            int n = list.size();
            if (n == 0) {
                return CompletableFuture.completedFuture(List.of());
            }
            Ctx c = ctx.child();
            Object[] results = new Object[n];
            AtomicInteger next = new AtomicInteger();
            AtomicInteger remaining = new AtomicInteger(n);
            CompletableFuture<List<R>> out = new CompletableFuture<>();
            Runnable[] startNext = new Runnable[1];
            startNext[0] = () -> {
                int i = next.getAndIncrement();
                if (i >= n || out.isDone()) {
                    return;
                }
                defer(() -> f.apply(list.get(i))).eval(c).whenComplete((v, e) -> {
                    if (e != null) {
                        if (out.completeExceptionally(Eval.unwrap(e))) {
                            c.cancel();
                        }
                        return;
                    }
                    results[i] = v;
                    if (remaining.decrementAndGet() == 0) {
                        @SuppressWarnings("unchecked")
                        List<R> l = (List<R>) Arrays.asList(results);
                        out.complete(l);
                        c.release();
                    } else {
                        startNext[0].run();
                    }
                });
            };
            for (int k = 0; k < Math.min(maxConcurrency, n); k++) {
                startNext[0].run();
            }
            return out;
        });
    }

    /** Reduces the values of all expressions, evaluated in parallel, with {@code op}. */
    public static <T> Expr<T> reduce(List<? extends Expr<? extends T>> exprs, T identity, BinaryOperator<T> op) {
        return Async.<T>parList(exprs).map(l -> {
            T acc = identity;
            for (T v : l) {
                acc = op.apply(acc, v);
            }
            return acc;
        });
    }

    /**
     * Evaluates {@code body} once a permit from {@code limiter} is free, and returns the
     * permit when it completes. Waiting holds no thread.
     */
    public static <T> Expr<T> limit(Limiter limiter, Expr<T> body) {
        return new Expr<>(ctx -> {
            CompletableFuture<Void> permit = limiter.acquire();
            Runnable hook = () -> permit.cancel(false);
            ctx.onCancel(hook);
            return permit.thenCompose(v -> {
                ctx.removeOnCancel(hook);
                return body.eval(ctx).whenComplete((r, e) -> limiter.release());
            });
        });
    }

    /**
     * Atomic Expression: runs {@code body} inline, on the thread that reaches it, while
     * holding the guards of {@code keyA} and {@code keyB} (taken in a global order, so it
     * cannot deadlock). For short updates of shared state; no thread hop, no queueing.
     */
    public static <T> Expr<T> atomic(Guards guards, int keyA, int keyB, ThrowingSupplier<T> body) {
        return new Expr<>(ctx -> {
            try {
                return CompletableFuture.completedFuture(guards.locked(keyA, keyB, body));
            } catch (Throwable t) {
                return CompletableFuture.failedFuture(t);
            }
        });
    }

    /** Atomic Expression over one key. */
    public static <T> Expr<T> atomic(Guards guards, int key, ThrowingSupplier<T> body) {
        return new Expr<>(ctx -> {
            try {
                return CompletableFuture.completedFuture(guards.locked(key, body));
            } catch (Throwable t) {
                return CompletableFuture.failedFuture(t);
            }
        });
    }

    /**
     * Parallel For over {@code 0..n-1} with a grain: indices are run in chunks of
     * {@code grain} as CPU leaves, so the per-expression cost is paid once per chunk, not
     * once per index. Use for fine-grained data-parallel loops where each index is cheap.
     * A grain of 0 picks one that gives about 8 chunks per CPU worker.
     */
    public static Expr<Void> parFor(int n, int grain, java.util.function.IntConsumer body) {
        return defer(() -> {
            int g = grain > 0 ? grain
                    : Math.max(1, n / (8 * Math.max(1, Runtime.getRuntime().availableProcessors())));
            List<Expr<Void>> chunks = new ArrayList<>((n + g - 1) / g);
            for (int start = 0; start < n; start += g) {
                int s = start;
                int e = Math.min(n, start + g);
                chunks.add(compute(() -> {
                    for (int i = s; i < e; i++) {
                        body.accept(i);
                    }
                    return null;
                }));
            }
            return parList(chunks).map(l -> null);
        });
    }

    // =================================================================== control flow

    /** If Expression: evaluates {@code cond}, then exactly one of the branches. */
    public static <T> Expr<T> ifThen(Expr<Boolean> cond, Expr<T> thenExpr, Expr<T> elseExpr) {
        return new Expr<>(ctx -> cond.eval(ctx)
                .thenCompose(b -> Boolean.TRUE.equals(b) ? thenExpr.eval(ctx) : elseExpr.eval(ctx)),
                anySync(cond, thenExpr, elseExpr) ? ctx -> Boolean.TRUE.equals(cond.evalSync(ctx))
                        ? thenExpr.evalSync(ctx) : elseExpr.evalSync(ctx) : null);
    }

    /** Switch Expression: evaluates the selector, then the matching case (or {@code otherwise}). */
    public static <K, T> Expr<T> match(Expr<K> selector, Map<K, Expr<T>> cases, Expr<T> otherwise) {
        Map<K, Expr<T>> copy = Map.copyOf(cases);
        boolean direct = selector.isSync() || otherwise.isSync() || anySync(List.copyOf(copy.values()));
        return new Expr<>(ctx -> selector.eval(ctx)
                .thenCompose(k -> copy.getOrDefault(k, otherwise).eval(ctx)),
                direct ? ctx -> copy.getOrDefault(selector.evalSync(ctx), otherwise).evalSync(ctx) : null);
    }

    /** While Expression: evaluates {@code body} for as long as {@code cond} evaluates to true. Returns the iteration count. */
    public static Expr<Integer> whileDo(Expr<Boolean> cond, Expr<?> body) {
        return new Expr<>(ctx -> {
            CompletableFuture<Integer> out = new CompletableFuture<>();
            loop(ctx, cond, body, 0, out);
            return out;
        });
    }

    private static void loop(Ctx ctx, Expr<Boolean> cond, Expr<?> body, int count, CompletableFuture<Integer> out) {
        // trampolined so long synchronous loops do not grow the stack
        int i = count;
        while (true) {
            CompletableFuture<Boolean> c = cond.eval(ctx);
            if (!c.isDone()) {
                int at = i;
                c.whenComplete((b, e) -> continueLoop(ctx, cond, body, at, out, b, e));
                return;
            }
            Boolean b;
            try {
                b = c.join();
            } catch (Throwable e) {
                out.completeExceptionally(Eval.unwrap(e));
                return;
            }
            if (!Boolean.TRUE.equals(b)) {
                out.complete(i);
                return;
            }
            CompletableFuture<?> r = body.eval(ctx);
            if (!r.isDone()) {
                int at = i + 1;
                r.whenComplete((v, e) -> {
                    if (e != null) {
                        out.completeExceptionally(Eval.unwrap(e));
                    } else {
                        loop(ctx, cond, body, at, out);
                    }
                });
                return;
            }
            if (r.isCompletedExceptionally()) {
                r.whenComplete((v, e) -> out.completeExceptionally(Eval.unwrap(e)));
                return;
            }
            i++;
        }
    }

    private static void continueLoop(Ctx ctx, Expr<Boolean> cond, Expr<?> body, int i,
                                     CompletableFuture<Integer> out, Boolean b, Throwable e) {
        if (e != null) {
            out.completeExceptionally(Eval.unwrap(e));
        } else if (!Boolean.TRUE.equals(b)) {
            out.complete(i);
        } else {
            body.eval(ctx).whenComplete((v, err) -> {
                if (err != null) {
                    out.completeExceptionally(Eval.unwrap(err));
                } else {
                    loop(ctx, cond, body, i + 1, out);
                }
            });
        }
    }

    /** Try Catch Expression: if {@code body} fails, evaluates the expression returned by {@code handler}. */
    public static <T> Expr<T> tryCatch(Expr<T> body, Function<Throwable, Expr<T>> handler) {
        return new Expr<>(ctx -> body.eval(ctx).exceptionallyCompose(e -> {
            Throwable err = Eval.unwrap(e);
            if (ctx.isCancelled()) {
                return CompletableFuture.failedFuture(err);
            }
            return handler.apply(err).eval(ctx);
        }));
    }

    /** Evaluates {@code body} in a nested variable scope: its {@code let}s are not visible outside. */
    public static <T> Expr<T> scope(Expr<T> body) {
        return new Expr<>(ctx -> {
            Ctx inner = ctx.childScope();
            return body.eval(inner).whenComplete((v, e) -> inner.release());
        }, body.isSync() ? ctx -> {
            Ctx inner = ctx.childScope();
            try {
                return body.evalSync(inner);
            } finally {
                inner.release();
            }
        } : null);
    }

    // =================================================================== variables

    /** Let Expression: evaluates {@code e}, stores its value in {@code var}, and produces the value. */
    public static <T> Expr<T> let(Var<T> var, Expr<T> e) {
        return new Expr<>(ctx -> e.eval(ctx).thenApply(v -> {
            ctx.vars.put(var, v);
            return v;
        }), e.isSync() ? ctx -> {
            T v = e.evalSync(ctx);
            ctx.vars.put(var, v);
            return v;
        } : null);
    }

    /** Read Memory Expression: produces the current value of {@code var}. */
    public static <T> Expr<T> read(Var<T> var) {
        return new Expr<>(ctx -> CompletableFuture.completedFuture(ctx.vars.get(var)), ctx -> ctx.vars.get(var));
    }

    // =================================================================== arithmetic (operands in parallel)

    /** Plus Expression (operator {@code |+|}): evaluates both operands in parallel and adds them. */
    public static <T> Expr<T> plus(Expr<T> a, Expr<T> b) {
        return combine(a, b, (x, y) -> Numbers.apply(Numbers.Op.ADD, x, y));
    }

    public static <T> Expr<T> minus(Expr<T> a, Expr<T> b) {
        return combine(a, b, (x, y) -> Numbers.apply(Numbers.Op.SUB, x, y));
    }

    public static <T> Expr<T> times(Expr<T> a, Expr<T> b) {
        return combine(a, b, (x, y) -> Numbers.apply(Numbers.Op.MUL, x, y));
    }

    public static <T> Expr<T> div(Expr<T> a, Expr<T> b) {
        return combine(a, b, (x, y) -> Numbers.apply(Numbers.Op.DIV, x, y));
    }

    public static <T> Expr<T> mod(Expr<T> a, Expr<T> b) {
        return combine(a, b, (x, y) -> Numbers.apply(Numbers.Op.MOD, x, y));
    }

    public static <T> Expr<T> negate(Expr<T> a) {
        return a.map(Numbers::negate);
    }

    /** Sums all values, evaluating the operands in parallel. */
    @SafeVarargs
    public static <T> Expr<T> sum(Expr<T>... exprs) {
        return sum(Arrays.asList(exprs));
    }

    public static <T> Expr<T> sum(List<Expr<T>> exprs) {
        if (exprs.isEmpty()) {
            throw new IllegalArgumentException("sum needs at least one expression");
        }
        return Async.<T>parList(exprs).map(l -> {
            T acc = l.get(0);
            for (int i = 1; i < l.size(); i++) {
                acc = Numbers.apply(Numbers.Op.ADD, acc, l.get(i));
            }
            return acc;
        });
    }

    // =================================================================== comparison and logic

    /** Equal Expression: evaluates both operands in parallel and compares them. */
    public static <T> Expr<Boolean> eq(Expr<T> a, Expr<T> b) {
        return combine(a, b, Objects::equals);
    }

    public static <T> Expr<Boolean> ne(Expr<T> a, Expr<T> b) {
        return combine(a, b, (x, y) -> !Objects.equals(x, y));
    }

    /** Compare Expression: evaluates both operands in parallel and returns {@code a.compareTo(b)}. */
    public static <T extends Comparable<? super T>> Expr<Integer> compare(Expr<T> a, Expr<T> b) {
        return combine(a, b, Comparable::compareTo);
    }

    public static <T extends Comparable<? super T>> Expr<Boolean> lt(Expr<T> a, Expr<T> b) {
        return compare(a, b).map(c -> c < 0);
    }

    public static <T extends Comparable<? super T>> Expr<Boolean> gt(Expr<T> a, Expr<T> b) {
        return compare(a, b).map(c -> c > 0);
    }

    public static Expr<Boolean> not(Expr<Boolean> a) {
        return a.map(b -> !b);
    }

    /**
     * And Expression: evaluates both operands in parallel. As soon as either produces
     * {@code false} the result is {@code false} and the other operand is cancelled.
     */
    public static Expr<Boolean> and(Expr<Boolean> a, Expr<Boolean> b) {
        return shortCircuit(a, b, false);
    }

    /**
     * Or Expression: evaluates both operands in parallel. As soon as either produces
     * {@code true} the result is {@code true} and the other operand is cancelled.
     */
    public static Expr<Boolean> or(Expr<Boolean> a, Expr<Boolean> b) {
        return shortCircuit(a, b, true);
    }

    private static Expr<Boolean> shortCircuit(Expr<Boolean> a, Expr<Boolean> b, boolean decisive) {
        return new Expr<>(ctx -> {
            Ctx c = ctx.child();
            CompletableFuture<Boolean> out = new CompletableFuture<>();
            AtomicInteger remaining = new AtomicInteger(2);
            out.whenComplete((v, e) -> c.cancel());
            for (Expr<Boolean> e : List.of(a, b)) {
                e.eval(c).whenComplete((v, err) -> {
                    if (err != null) {
                        out.completeExceptionally(Eval.unwrap(err));
                    } else if (Boolean.valueOf(decisive).equals(v)) {
                        out.complete(decisive);
                    } else if (remaining.decrementAndGet() == 0) {
                        out.complete(!decisive);
                    }
                });
            }
            return out;
        });
    }
}
