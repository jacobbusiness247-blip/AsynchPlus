package io.asyncplus.fair.fine;

import io.asyncplus.Par;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveTask;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * The one primitive the fine-grained problems are written against: "these two calls are
 * independent". Each problem is written once; only the implementation of {@code both}
 * (and whether the code uses a sequential cutoff) changes between styles.
 */
public interface Fork {
    <A, B, R> R both(Supplier<A> a, Supplier<B> b, BiFunction<? super A, ? super B, ? extends R> f);

    <T> T run(Supplier<T> body);

    /** {@code both} for long values; styles may override it to avoid boxing. */
    default long bothLong(java.util.function.LongSupplier a, java.util.function.LongSupplier b,
                          java.util.function.LongBinaryOperator f) {
        return both(a::getAsLong, b::getAsLong, f::applyAsLong);
    }

    /** No parallelism: both calls run one after the other. */
    Fork SEQ = new Fork() {
        public <A, B, R> R both(Supplier<A> a, Supplier<B> b, BiFunction<? super A, ? super B, ? extends R> f) {
            return f.apply(a.get(), b.get());
        }

        public long bothLong(java.util.function.LongSupplier a, java.util.function.LongSupplier b,
                             java.util.function.LongBinaryOperator f) {
            return f.applyAsLong(a.getAsLong(), b.getAsLong());
        }

        public <T> T run(Supplier<T> body) {
            return body.get();
        }
    };

    /** Plain fork/join: every call to both forks a task (what a cutoff-free fork/join program does). */
    final class ForkJoin implements Fork {
        private final ForkJoinPool pool;
        public final java.util.concurrent.atomic.LongAdder tasks = new java.util.concurrent.atomic.LongAdder();

        public ForkJoin(int workers) {
            pool = new ForkJoinPool(workers);
        }

        static final class T<V> extends RecursiveTask<V> {
            final Supplier<V> s;

            T(Supplier<V> s) {
                this.s = s;
            }

            protected V compute() {
                return s.get();
            }
        }

        public <A, B, R> R both(Supplier<A> a, Supplier<B> b, BiFunction<? super A, ? super B, ? extends R> f) {
            T<B> t = new T<>(b);
            tasks.increment();
            t.fork();
            A va = a.get();
            return f.apply(va, t.join());
        }

        public <T1> T1 run(Supplier<T1> body) {
            return pool.invoke(new T<>(body));
        }
    }

    /**
     * What typical Java looks like: a fixed pool of {@code threads} platform threads and a
     * coarse split. The top {@code levels} levels of the recursion hand one side to the pool
     * as a Future (2^levels - 1 tasks, each with its own thread, so waiting cannot deadlock);
     * everything below runs sequentially.
     */
    final class Typical implements Fork {
        private final java.util.concurrent.ExecutorService pool;
        private final int levels;
        private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);
        public final java.util.concurrent.atomic.LongAdder tasks = new java.util.concurrent.atomic.LongAdder();

        public Typical(int threads, int levels) {
            this.pool = java.util.concurrent.Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r);
                t.setDaemon(true);
                return t;
            });
            this.levels = levels;
        }

        public <A, B, R> R both(Supplier<A> a, Supplier<B> b, BiFunction<? super A, ? super B, ? extends R> f) {
            int[] d = DEPTH.get();
            if (d[0] >= levels) {
                return f.apply(a.get(), b.get());
            }
            int child = d[0] + 1;
            tasks.increment();
            java.util.concurrent.Future<B> fb = pool.submit(() -> {
                int[] dd = DEPTH.get();
                int saved = dd[0];
                dd[0] = child;
                try {
                    return b.get();
                } finally {
                    dd[0] = saved;
                }
            });
            int saved = d[0];
            d[0] = child;
            A va;
            try {
                va = a.get();
            } finally {
                d[0] = saved;
            }
            try {
                return f.apply(va, fb.get());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        public <T> T run(Supplier<T> body) {
            return body.get();
        }
    }

    /** The first Par runtime, on a plain ForkJoinPool (for comparison with the new scheduler). */
    Fork PAR_FJ = new Fork() {
        public <A, B, R> R both(Supplier<A> a, Supplier<B> b, BiFunction<? super A, ? super B, ? extends R> f) {
            return io.asyncplus.ParFj.both(a, b, f);
        }

        public long bothLong(java.util.function.LongSupplier a, java.util.function.LongSupplier b,
                             java.util.function.LongBinaryOperator f) {
            return io.asyncplus.ParFj.bothLong(a, b, f);
        }

        public <T> T run(Supplier<T> body) {
            return io.asyncplus.ParFj.run(body);
        }
    };

    /** AsyncPlus fine-grained parallelism with the current {@link Par} policy. */
    Fork PAR = new Fork() {
        public <A, B, R> R both(Supplier<A> a, Supplier<B> b, BiFunction<? super A, ? super B, ? extends R> f) {
            return Par.both(a, b, f);
        }

        public long bothLong(java.util.function.LongSupplier a, java.util.function.LongSupplier b,
                             java.util.function.LongBinaryOperator f) {
            return Par.bothLong(a, b, f);
        }

        public <T> T run(Supplier<T> body) {
            return Par.run(body);
        }
    };
}
