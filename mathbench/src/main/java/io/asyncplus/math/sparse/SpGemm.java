package io.asyncplus.math.sparse;

import io.asyncplus.Par;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;
import java.util.stream.IntStream;
import org.ejml.concurrency.EjmlConcurrency;
import org.ejml.data.DMatrixSparseCSC;
import org.ejml.sparse.csc.CommonOps_DSCC;
import org.ejml.sparse.csc.CommonOps_MT_DSCC;

/** The styles of C = A * B compared by the benchmark. All but EJML share Gustavson's row code. */
public final class SpGemm {
    private SpGemm() {
    }

    /** Plain sequential code (the code the AsyncPlus style is compiled from). */
    public static Csr sequential(Csr a, Csr b) {
        return Gustavson.multiply(a, b);
    }

    /** AsyncPlus: the generated {@code GustavsonPar}, row loops split lazily when a core is idle. */
    public static Csr asyncPlus(Csr a, Csr b) {
        return Par.run(() -> GustavsonPar.multiply(a, b));
    }

    /** What a Java developer typically writes: a parallel stream over the rows, twice. */
    public static Csr parallelStream(Csr a, Csr b) {
        int n = a.rows();
        int[] rowPtr = new int[n + 1];
        IntStream.range(0, n).parallel().forEach(i -> Gustavson.countRow(a, b, i, rowPtr));
        for (int i = 0; i < n; i++) {
            rowPtr[i + 1] += rowPtr[i];
        }
        int[] col = new int[rowPtr[n]];
        double[] val = new double[rowPtr[n]];
        IntStream.range(0, n).parallel().forEach(i -> Gustavson.fillRow(a, b, i, rowPtr, col, val));
        return new Csr(n, b.cols(), rowPtr, col, val);
    }

    /**
     * Strong expert version: rows cut into {@code chunksPerCore * cores} contiguous chunks of
     * equal estimated work (multiply-adds, from a prefix sum over the rows), run as fork/join
     * tasks. This is how serious sparse libraries balance SpGEMM. One knob: chunks per core.
     */
    public static Csr balanced(Csr a, Csr b, ForkJoinPool pool, int chunksPerCore) {
        int n = a.rows();
        long[] rowFlops = a.rowFlops(b);
        int chunks = Math.max(1, pool.getParallelism() * chunksPerCore);
        int[] bounds = balancedBounds(rowFlops, chunks);
        int[] rowPtr = new int[n + 1];
        runChunks(pool, bounds, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                Gustavson.countRow(a, b, i, rowPtr);
            }
        });
        for (int i = 0; i < n; i++) {
            rowPtr[i + 1] += rowPtr[i];
        }
        int[] col = new int[rowPtr[n]];
        double[] val = new double[rowPtr[n]];
        runChunks(pool, bounds, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                Gustavson.fillRow(a, b, i, rowPtr, col, val);
            }
        });
        return new Csr(n, b.cols(), rowPtr, col, val);
    }

    /** Chunk boundaries so that each chunk holds about total / chunks multiply-adds. */
    static int[] balancedBounds(long[] rowFlops, int chunks) {
        long total = 0;
        for (long f : rowFlops) {
            total += f + 1; // +1: an empty row still costs a little
        }
        List<Integer> b = new ArrayList<>();
        b.add(0);
        long acc = 0;
        int next = 1;
        for (int i = 0; i < rowFlops.length; i++) {
            acc += rowFlops[i] + 1;
            if (acc >= total * next / chunks && i + 1 < rowFlops.length) {
                b.add(i + 1);
                while (next < chunks && acc >= total * next / chunks) {
                    next++;
                }
            }
        }
        b.add(rowFlops.length);
        return b.stream().mapToInt(Integer::intValue).toArray();
    }

    interface RangeBody {
        void run(int lo, int hi);
    }

    private static void runChunks(ForkJoinPool pool, int[] bounds, RangeBody body) {
        List<RecursiveAction> tasks = new ArrayList<>(bounds.length - 1);
        for (int c = 0; c + 1 < bounds.length; c++) {
            int lo = bounds[c];
            int hi = bounds[c + 1];
            tasks.add(new RecursiveAction() {
                @Override
                protected void compute() {
                    body.run(lo, hi);
                }
            });
        }
        pool.invoke(new RecursiveAction() {
            @Override
            protected void compute() {
                invokeAll(tasks);
            }
        });
    }

    // ------------------------------------------------------------------ EJML

    /**
     * EJML stores matrices by column (CSC). The CSR arrays of A, read as CSC, are A transposed,
     * so EJML computes B^T * A^T = (A * B)^T, whose CSC arrays are A * B in CSR. No copying.
     */
    public static DMatrixSparseCSC toEjmlTransposed(Csr m) {
        DMatrixSparseCSC t = new DMatrixSparseCSC(m.cols(), m.rows(), 0);
        t.col_idx = m.rowPtr();
        t.nz_rows = m.col();
        t.nz_values = m.val();
        t.nz_length = (int) m.nnz();
        t.indicesSorted = true;
        return t;
    }

    static Csr fromEjmlTransposed(DMatrixSparseCSC t) {
        return new Csr(t.numCols, t.numRows, t.col_idx, java.util.Arrays.copyOf(t.nz_rows, t.nz_length),
                java.util.Arrays.copyOf(t.nz_values, t.nz_length));
    }

    /** EJML, one thread: {@code CommonOps_DSCC.mult}. */
    public static Csr ejml(DMatrixSparseCSC at, DMatrixSparseCSC bt) {
        DMatrixSparseCSC ct = CommonOps_DSCC.mult(bt, at, null);
        return fromEjmlTransposed(ct);
    }

    /**
     * EJML, multi-threaded: {@code CommonOps_MT_DSCC.mult}, which cuts the output columns (our
     * rows) into equal blocks, one per thread, and stitches the blocks together.
     */
    public static Csr ejmlMt(DMatrixSparseCSC at, DMatrixSparseCSC bt) {
        DMatrixSparseCSC ct = CommonOps_MT_DSCC.mult(bt, at, null);
        return fromEjmlTransposed(ct);
    }

    public static void setEjmlThreads(int threads) {
        EjmlConcurrency.setMaxThreads(threads);
    }
}
