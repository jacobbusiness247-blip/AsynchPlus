package io.asyncplus.fair.fine;

import static io.asyncplus.Async.combine;
import static io.asyncplus.Async.defer;
import static io.asyncplus.Async.of;

import io.asyncplus.Expr;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * Fine-grained problems. Each is written once against {@link Fork}; {@code cutoff} is the
 * size below which the code switches to plain sequential code (0 = never, every call is a
 * parallel opportunity). Sequential reference versions and an AsyncPlus-expression version
 * (the library as it was before Par) are included.
 */
public final class Problems {
    private Problems() {
    }

    // ------------------------------------------------------------------ fib

    public static long fibSeq(int n) {
        return n < 2 ? n : fibSeq(n - 1) + fibSeq(n - 2);
    }

    public static long fib(Fork f, int n, int cutoff) {
        if (n < 2) {
            return n;
        }
        if (n < cutoff) {
            return fibSeq(n);
        }
        return f.bothLong(() -> fib(f, n - 1, cutoff), () -> fib(f, n - 2, cutoff), Long::sum);
    }

    /** AsyncPlus, allocation-free form: no cutoff, written like the sequential code. */
    public static long fibPar(int n) {
        return n < 2 ? n : io.asyncplus.Par.bothLong(Problems::fibPar, n - 1, n - 2, Long::sum);
    }

    public static Expr<Long> fibExpr(int n) {
        if (n < 2) {
            return of((long) n);
        }
        return combine(defer(() -> fibExpr(n - 1)), defer(() -> fibExpr(n - 2)), Long::sum);
    }

    /** Number of calls fib makes for n (to scale the expression version). */
    public static long fibCalls(int n) {
        return 2 * fibSeq(n + 1) - 1;
    }

    // ------------------------------------------------------------------ N-Queens

    public static long queensSeq(int n, int row, int cols, int d1, int d2) {
        if (row == n) {
            return 1;
        }
        long count = 0;
        int avail = ~(cols | d1 | d2) & ((1 << n) - 1);
        while (avail != 0) {
            int bit = avail & -avail;
            avail -= bit;
            count += queensSeq(n, row + 1, cols | bit, (d1 | bit) << 1, (d2 | bit) >>> 1);
        }
        return count;
    }

    public static long queens(Fork f, int n, int cutoffRow) {
        return queens(f, n, 0, 0, 0, 0, cutoffRow);
    }

    static long queens(Fork f, int n, int row, int cols, int d1, int d2, int cutoffRow) {
        if (row == n) {
            return 1;
        }
        if (cutoffRow > 0 && row >= cutoffRow) {
            return queensSeq(n, row, cols, d1, d2);
        }
        int avail = ~(cols | d1 | d2) & ((1 << n) - 1);
        return placeAny(f, n, row, cols, d1, d2, avail, cutoffRow);
    }

    /** Tries every free column in {@code avail}, splitting the set in halves as parallel opportunities. */
    static long placeAny(Fork f, int n, int row, int cols, int d1, int d2, int avail, int cutoffRow) {
        if (avail == 0) {
            return 0;
        }
        if (Integer.bitCount(avail) == 1) {
            return queens(f, n, row + 1, cols | avail, (d1 | avail) << 1, (d2 | avail) >>> 1, cutoffRow);
        }
        int half = lowHalf(avail);
        int rest = avail & ~half;
        return f.bothLong(() -> placeAny(f, n, row, cols, d1, d2, half, cutoffRow),
                () -> placeAny(f, n, row, cols, d1, d2, rest, cutoffRow), Long::sum);
    }

    private static int lowHalf(int set) {
        int k = Integer.bitCount(set) / 2;
        int out = 0;
        for (int i = 0; i < k; i++) {
            int bit = set & -set;
            set -= bit;
            out |= bit;
        }
        return out;
    }

    /** What a typical developer writes to parallelize N-Queens: a parallel stream over the first row. */
    public static long queensTopLevelStream(int n) {
        return IntStream.range(0, n).parallel()
                .mapToLong(c -> queensSeq(n, 1, 1 << c, (1 << c) << 1, (1 << c) >>> 1)).sum();
    }

    // ------------------------------------------------------------------ expression interpreter

    /** An arithmetic syntax tree; leaves do a little work so each node costs ~10 ns. */
    public static final class Node {
        final int op; // 0 leaf, 1 add, 2 mul, 3 xor
        final long value;
        final int size;
        final Node left;
        final Node right;

        Node(long value) {
            this.op = 0;
            this.value = value;
            this.size = 1;
            this.left = null;
            this.right = null;
        }

        Node(int op, Node l, Node r) {
            this.op = op;
            this.value = 0;
            this.size = 1 + l.size + r.size;
            this.left = l;
            this.right = r;
        }
    }

    /** A random, unbalanced tree with {@code leaves} leaves (split points uniform). */
    public static Node randomTree(int leaves, long seed) {
        return build(leaves, new SplittableRandom(seed));
    }

    private static Node build(int leaves, SplittableRandom r) {
        if (leaves == 1) {
            return new Node(r.nextLong());
        }
        int l = 1 + r.nextInt(leaves - 1);
        int op = 1 + r.nextInt(3);
        Node left = build(l, r);
        Node right = build(leaves - l, r);
        return new Node(op, left, right);
    }

    static long leaf(long v) {
        long h = v;
        for (int i = 0; i < 6; i++) {
            h ^= h << 13;
            h ^= h >>> 7;
            h ^= h << 17;
        }
        return h;
    }

    static long apply(int op, long a, long b) {
        return switch (op) {
            case 1 -> a + b;
            case 2 -> a * (b | 1);
            default -> a ^ b;
        };
    }

    public static long evalSeq(Node n) {
        return n.op == 0 ? leaf(n.value) : apply(n.op, evalSeq(n.left), evalSeq(n.right));
    }

    public static long eval(Fork f, Node n, int cutoff) {
        if (n.op == 0) {
            return leaf(n.value);
        }
        if (n.size < cutoff) {
            return evalSeq(n);
        }
        return f.bothLong(() -> eval(f, n.left, cutoff), () -> eval(f, n.right, cutoff), (a, b) -> apply(n.op, a, b));
    }

    private static final java.util.function.LongBinaryOperator[] OPS = {
        null, Long::sum, (a, b) -> a * (b | 1), (a, b) -> a ^ b};

    /** AsyncPlus, allocation-free form: no cutoff, written like the sequential code. */
    public static long evalPar(Node n) {
        return n.op == 0 ? leaf(n.value) : io.asyncplus.Par.bothLong(Problems::evalPar, n.left, n.right, OPS[n.op]);
    }

    public static Expr<Long> evalExpr(Node n) {
        if (n.op == 0) {
            return of(leaf(n.value));
        }
        return combine(defer(() -> evalExpr(n.left)), defer(() -> evalExpr(n.right)), (a, b) -> apply(n.op, a, b));
    }

    // ------------------------------------------------------------------ mergesort

    public static int[] randomInts(int n, long seed) {
        return new SplittableRandom(seed).ints(n).toArray();
    }

    public static void sortSeq(int[] a, int[] tmp, int lo, int hi) {
        if (hi - lo < 2) {
            return;
        }
        int mid = (lo + hi) >>> 1;
        sortSeq(a, tmp, lo, mid);
        sortSeq(a, tmp, mid, hi);
        merge(a, tmp, lo, mid, hi);
    }

    public static Void sort(Fork f, int[] a, int[] tmp, int lo, int hi, int cutoff) {
        if (hi - lo < 2) {
            return null;
        }
        if (hi - lo < cutoff) {
            sortSeq(a, tmp, lo, hi);
            return null;
        }
        int mid = (lo + hi) >>> 1;
        f.both(() -> sort(f, a, tmp, lo, mid, cutoff), () -> sort(f, a, tmp, mid, hi, cutoff), (x, y) -> null);
        merge(a, tmp, lo, mid, hi);
        return null;
    }

    static void merge(int[] a, int[] tmp, int lo, int mid, int hi) {
        System.arraycopy(a, lo, tmp, lo, hi - lo);
        int i = lo;
        int j = mid;
        for (int k = lo; k < hi; k++) {
            if (i < mid && (j >= hi || tmp[i] <= tmp[j])) {
                a[k] = tmp[i++];
            } else {
                a[k] = tmp[j++];
            }
        }
    }
}
