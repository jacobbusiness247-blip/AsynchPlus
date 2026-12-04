package io.asyncplus.fair.fine;

import io.asyncplus.Parallel;
import io.asyncplus.fair.fine.Problems.Node;

/**
 * Plain sequential code, exactly as a developer would write it, marked {@code @Parallel}. The
 * AsyncPlus compiler step generates {@code PlainPar} with the same methods running every
 * independent call as a parallel opportunity. No cutoffs, no thread pools, no Par calls here.
 */
public final class Plain {
    private Plain() {
    }

    @Parallel
    public static long fib(int n) {
        return n < 2 ? n : fib(n - 1) + fib(n - 2);
    }

    @Parallel
    public static long eval(Node n) {
        return n.op == 0 ? Problems.leaf(n.value) : Problems.apply(n.op, eval(n.left), eval(n.right));
    }

    @Parallel
    public static void sort(int[] a, int[] tmp, int lo, int hi) {
        if (hi - lo < 2) {
            return;
        }
        int mid = (lo + hi) >>> 1;
        sort(a, tmp, lo, mid);
        sort(a, tmp, mid, hi);
        Problems.merge(a, tmp, lo, mid, hi);
    }

    /** N-Queens as a beginner writes it: try every column of the row, count the solutions. */
    @Parallel
    public static long queens(int n, int row, int cols, int d1, int d2) {
        if (row == n) {
            return 1;
        }
        long count = 0;
        for (int c = 0; c < n; c++) {
            int bit = 1 << c;
            if (((cols | d1 | d2) & bit) == 0) {
                count += queens(n, row + 1, cols | bit, (d1 | bit) << 1, (d2 | bit) >>> 1);
            }
        }
        return count;
    }

    /** The same, sequential (the reference the generated code is compared with). */
    public static long queensSeq(int n, int row, int cols, int d1, int d2) {
        if (row == n) {
            return 1;
        }
        long count = 0;
        for (int c = 0; c < n; c++) {
            int bit = 1 << c;
            if (((cols | d1 | d2) & bit) == 0) {
                count += queensSeq(n, row + 1, cols | bit, (d1 | bit) << 1, (d2 | bit) >>> 1);
            }
        }
        return count;
    }

    /** The interpreter written with locals, the way most people write it. */
    @Parallel
    public static long weight(Node n) {
        if (n.op == 0) {
            return Problems.leaf(n.value);
        }
        long l = weight(n.left);
        long r = weight(n.right);
        return Problems.apply(n.op, l, r);
    }

    @Parallel
    public static int depth(Node n) {
        if (n.op == 0) {
            return 1;
        }
        int l = depth(n.left);
        int r = depth(n.right);
        return 1 + Math.max(l, r);
    }

    @Parallel
    public static String show(Node n) {
        if (n.op == 0) {
            return Long.toString(n.value);
        }
        String l = show(n.left);
        String r = show(n.right);
        return "(" + l + " " + n.op + " " + r + ")";
    }

    /** N-Queens the way a tuned sequential version is written: visit only the free columns. */
    @Parallel
    public static long queensBits(int n, int row, int cols, int d1, int d2) {
        if (row == n) {
            return 1;
        }
        long count = 0;
        int avail = ~(cols | d1 | d2) & ((1 << n) - 1);
        while (avail != 0) {
            int bit = avail & -avail;
            avail -= bit;
            count += queensBits(n, row + 1, cols | bit, (d1 | bit) << 1, (d2 | bit) >>> 1);
        }
        return count;
    }

    /** Parallel for-each over a List, summing. */
    @Parallel
    public static long totalWeight(java.util.List<Node> trees) {
        long total = 0;
        for (Node t : trees) {
            total += weight(t);
        }
        return total;
    }

    /** Parallel for-each over an array, with a side effect on each element only. */
    @Parallel
    public static void normalizeAll(long[][] rows) {
        for (long[] row : rows) {
            normalize(row);
        }
    }

    @Parallel
    public static void normalize(long[] row) {
        long max = 1;
        for (long x : row) {
            max = Math.max(max, Math.abs(x));
        }
        for (int j = 0; j < row.length; j++) {
            row[j] = row[j] * 1000 / max;
        }
    }
}
