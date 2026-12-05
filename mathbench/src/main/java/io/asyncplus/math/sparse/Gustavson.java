package io.asyncplus.math.sparse;

import io.asyncplus.Parallel;

/**
 * Sparse matrix times sparse matrix, C = A * B, by Gustavson's row-by-row algorithm, written
 * as plain sequential code. Row i of C is the sum of the rows k of B, scaled by A(i, k). Two
 * passes: count the entries of every row of C, then fill them in.
 *
 * <p>This is the code a developer writes and tests. The AsyncPlus compiler step
 * ({@code @Parallel}) generates {@code GustavsonPar}: the same methods, with both row loops
 * turned into loops that split whenever a core is idle. Rows are independent, so nothing else
 * changes. The other parallel styles in {@link SpGemm} call the same row functions.</p>
 */
public final class Gustavson {
    private Gustavson() {
    }

    @Parallel
    public static Csr multiply(Csr a, Csr b) {
        int n = a.rows();
        int[] rowPtr = new int[n + 1];
        for (int i = 0; i < n; i++) {
            countRow(a, b, i, rowPtr);
        }
        for (int i = 0; i < n; i++) {
            rowPtr[i + 1] += rowPtr[i];
        }
        int[] col = new int[rowPtr[n]];
        double[] val = new double[rowPtr[n]];
        for (int i = 0; i < n; i++) {
            fillRow(a, b, i, rowPtr, col, val);
        }
        return new Csr(n, b.cols(), rowPtr, col, val);
    }

    /** Pass 1: number of entries of row i of A * B, stored in {@code rowPtr[i + 1]}. */
    @Parallel
    public static void countRow(Csr a, Csr b, int i, int[] rowPtr) {
        Scratch s = Scratch.get(b.cols());
        int stamp = s.next();
        int[] mark = s.mark;
        int[] bp = b.rowPtr();
        int[] bc = b.col();
        int[] ac = a.col();
        int count = 0;
        for (int p = a.rowPtr()[i]; p < a.rowPtr()[i + 1]; p++) {
            int k = ac[p];
            for (int q = bp[k]; q < bp[k + 1]; q++) {
                int j = bc[q];
                if (mark[j] != stamp) {
                    mark[j] = stamp;
                    count++;
                }
            }
        }
        rowPtr[i + 1] = count;
    }

    /** Pass 2: the entries of row i of A * B, written at {@code rowPtr[i]} onwards. */
    @Parallel
    public static void fillRow(Csr a, Csr b, int i, int[] rowPtr, int[] col, double[] val) {
        Scratch s = Scratch.get(b.cols());
        int stamp = s.next();
        int[] mark = s.mark;
        int[] where = s.where;
        int[] bp = b.rowPtr();
        int[] bc = b.col();
        double[] bv = b.val();
        int[] ac = a.col();
        double[] av = a.val();
        int out = rowPtr[i];
        for (int p = a.rowPtr()[i]; p < a.rowPtr()[i + 1]; p++) {
            int k = ac[p];
            double x = av[p];
            for (int q = bp[k]; q < bp[k + 1]; q++) {
                int j = bc[q];
                if (mark[j] != stamp) {
                    mark[j] = stamp;
                    where[j] = out;
                    col[out] = j;
                    val[out++] = x * bv[q];
                } else {
                    val[where[j]] += x * bv[q];
                }
            }
        }
    }

    /**
     * Per-thread dense marker array (the "sparse accumulator"). Every style uses it, so the
     * styles differ only in how rows are handed to threads.
     */
    static final class Scratch {
        private static final ThreadLocal<Scratch> LOCAL = new ThreadLocal<>();
        int[] mark = new int[0];
        int[] where = new int[0];
        int stamp;

        static Scratch get(int cols) {
            Scratch s = LOCAL.get();
            if (s == null) {
                s = new Scratch();
                LOCAL.set(s);
            }
            if (s.mark.length < cols) {
                s.mark = new int[cols];
                s.where = new int[cols];
                s.stamp = 0;
            }
            return s;
        }

        int next() {
            if (++stamp == Integer.MAX_VALUE) {
                java.util.Arrays.fill(mark, 0);
                stamp = 1;
            }
            return stamp;
        }
    }
}
