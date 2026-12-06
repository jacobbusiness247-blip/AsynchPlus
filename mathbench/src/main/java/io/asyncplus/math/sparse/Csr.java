package io.asyncplus.math.sparse;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.zip.GZIPInputStream;

/**
 * A sparse matrix in compressed sparse row form: row {@code i} holds the entries
 * {@code rowPtr[i] .. rowPtr[i + 1] - 1} of {@code col} and {@code val}. Inputs built here have
 * sorted, unique column indices in every row; products may come out unsorted (Gustavson order).
 */
public record Csr(int rows, int cols, int[] rowPtr, int[] col, double[] val) {

    public long nnz() {
        return rowPtr[rows];
    }

    public int rowLength(int i) {
        return rowPtr[i + 1] - rowPtr[i];
    }

    /** Multiply-adds needed for {@code this * b}: for every entry (i, k), the length of row k of b. */
    public long flops(Csr b) {
        long f = 0;
        for (int p = 0; p < nnz(); p++) {
            f += b.rowLength(col[p]);
        }
        return f;
    }

    /** Multiply-adds per row of {@code this * b}. */
    public long[] rowFlops(Csr b) {
        long[] f = new long[rows];
        for (int i = 0; i < rows; i++) {
            long s = 0;
            for (int p = rowPtr[i]; p < rowPtr[i + 1]; p++) {
                s += b.rowLength(col[p]);
            }
            f[i] = s;
        }
        return f;
    }

    /** Copy with the column indices of every row sorted (values follow). */
    public Csr sorted() {
        int[] c = col.clone();
        double[] v = val.clone();
        for (int i = 0; i < rows; i++) {
            sortRow(c, v, rowPtr[i], rowPtr[i + 1]);
        }
        return new Csr(rows, cols, rowPtr, c, v);
    }

    private static void sortRow(int[] c, double[] v, int lo, int hi) {
        for (int i = lo + 1; i < hi; i++) {
            if (c[i] < c[i - 1]) {
                long[] packed = new long[hi - lo];
                for (int k = lo; k < hi; k++) {
                    packed[k - lo] = ((long) c[k] << 32) | (k - lo);
                }
                Arrays.sort(packed);
                double[] vv = Arrays.copyOfRange(v, lo, hi);
                for (int k = lo; k < hi; k++) {
                    c[k] = (int) (packed[k - lo] >>> 32);
                    v[k] = vv[(int) packed[k - lo]];
                }
                return;
            }
        }
    }

    /**
     * True if both matrices hold the same entries (rows sorted first), values equal within a
     * relative tolerance: the order of additions differs between styles.
     */
    public boolean sameAs(Csr o, double tol) {
        if (rows != o.rows || cols != o.cols || !Arrays.equals(rowPtr, o.rowPtr)) {
            return false;
        }
        Csr a = sorted();
        Csr b = o.sorted();
        if (!Arrays.equals(a.col, b.col)) {
            return false;
        }
        for (int p = 0; p < a.val.length; p++) {
            double x = a.val[p];
            double y = b.val[p];
            if (Math.abs(x - y) > tol * Math.max(1.0, Math.max(Math.abs(x), Math.abs(y)))) {
                return false;
            }
        }
        return true;
    }

    /** Order-independent fingerprint: nnz, sum of values and a hash of the (row, col) pattern. */
    public String fingerprint() {
        long h = 0;
        double sum = 0;
        for (int i = 0; i < rows; i++) {
            for (int p = rowPtr[i]; p < rowPtr[i + 1]; p++) {
                long z = (long) i * 0x9E3779B97F4A7C15L ^ (col[p] + 0x632BE59BD9B4E019L);
                z = (z ^ (z >>> 31)) * 0xBF58476D1CE4E5B9L;
                h += z ^ (z >>> 29);
                sum += val[p];
            }
        }
        return nnz() + "/" + Long.toHexString(h) + "/" + String.format("%.6e", sum);
    }

    // ------------------------------------------------------------------ building

    /** Builds a matrix from coordinate lists: duplicates are summed, rows sorted. */
    public static Csr fromCoo(int rows, int cols, int[] r, int[] c, double[] v, int count) {
        int[] start = new int[rows + 1];
        for (int k = 0; k < count; k++) {
            start[r[k] + 1]++;
        }
        for (int i = 0; i < rows; i++) {
            start[i + 1] += start[i];
        }
        int[] next = Arrays.copyOf(start, rows);
        long[] packed = new long[count]; // column << 32 | original position, bucketed by row
        for (int k = 0; k < count; k++) {
            packed[next[r[k]]++] = ((long) c[k] << 32) | k;
        }
        int[] rowPtr = new int[rows + 1];
        int[] col = new int[count];
        double[] val = new double[count];
        int n = 0;
        for (int i = 0; i < rows; i++) {
            Arrays.sort(packed, start[i], start[i + 1]);
            int last = -1;
            for (int q = start[i]; q < start[i + 1]; q++) {
                int j = (int) (packed[q] >>> 32);
                int k = (int) packed[q];
                if (j == last) {
                    val[n - 1] += v[k];
                } else {
                    col[n] = j;
                    val[n++] = v[k];
                    last = j;
                }
            }
            rowPtr[i + 1] = n;
        }
        return new Csr(rows, cols, rowPtr, Arrays.copyOf(col, n), Arrays.copyOf(val, n));
    }

    /**
     * R-MAT graph (Chakrabarti et al. 2004), the generator behind Graph500 and the GAP Kronecker
     * inputs: 2^scale vertices, edgeFactor * 2^scale edges. {@code a} is the skew dial: 0.25 gives
     * an even random graph, 0.57 (with b = c = 0.19) the Graph500 power-law graph. Vertex ids are
     * permuted so heavy rows are scattered, as in real data. Values are small integers, so sums
     * are exact and every style must give the same numbers.
     */
    public static Csr rmat(int scale, int edgeFactor, double a, long seed) {
        return rmat(scale, edgeFactor, a, seed, true);
    }

    /**
     * R-MAT with or without the vertex permutation. Without it the heavy vertices keep low ids,
     * so heavy rows sit together at the top of the matrix, as in real matrices whose rows are in
     * crawl, time or id order.
     */
    public static Csr rmat(int scale, int edgeFactor, double a, long seed, boolean permute) {
        int n = 1 << scale;
        int m = edgeFactor * n;
        double b = (1 - a) / 3;
        double c = b;
        SplittableRandom rnd = new SplittableRandom(seed);
        int[] perm = new int[n];
        for (int i = 0; i < n; i++) {
            perm[i] = i;
        }
        for (int i = n - 1; permute && i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            int t = perm[i];
            perm[i] = perm[j];
            perm[j] = t;
        }
        int[] r = new int[m];
        int[] cc = new int[m];
        double[] v = new double[m];
        for (int e = 0; e < m; e++) {
            int u = 0;
            int w = 0;
            for (int bit = 0; bit < scale; bit++) {
                double x = rnd.nextDouble();
                if (x < a) {
                    // top-left
                } else if (x < a + b) {
                    w |= 1 << bit;
                } else if (x < a + b + c) {
                    u |= 1 << bit;
                } else {
                    u |= 1 << bit;
                    w |= 1 << bit;
                }
            }
            r[e] = perm[u];
            cc[e] = perm[w];
            v[e] = 1 + rnd.nextInt(3);
        }
        return fromCoo(n, n, r, cc, v, m);
    }

    /**
     * 5-point (2D) or 7-point (3D) Laplacian on a grid: every row has the same few entries. The
     * even control, like a finite-element or road matrix.
     */
    public static Csr grid(int side, int dims) {
        int n = dims == 2 ? side * side : side * side * side;
        int maxPerRow = dims == 2 ? 5 : 7;
        int[] r = new int[n * maxPerRow];
        int[] c = new int[n * maxPerRow];
        double[] v = new double[n * maxPerRow];
        int k = 0;
        int[] strides = dims == 2 ? new int[] {1, side} : new int[] {1, side, side * side};
        for (int i = 0; i < n; i++) {
            r[k] = i;
            c[k] = i;
            v[k++] = 2 * dims;
            for (int d = 0; d < dims; d++) {
                int s = strides[d];
                int coord = (i / s) % side;
                if (coord > 0) {
                    r[k] = i;
                    c[k] = i - s;
                    v[k++] = -1;
                }
                if (coord < side - 1) {
                    r[k] = i;
                    c[k] = i + s;
                    v[k++] = -1;
                }
            }
        }
        return fromCoo(n, n, r, c, v, k);
    }

    /**
     * Reads a Matrix Market coordinate file (.mtx or .mtx.gz), as distributed by the SuiteSparse
     * Matrix Collection. Pattern matrices get value 1; symmetric ones are expanded.
     */
    public static Csr readMatrixMarket(Path file) throws IOException {
        InputStream in = Files.newInputStream(file);
        if (file.toString().endsWith(".gz")) {
            in = new GZIPInputStream(in, 1 << 16);
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII), 1 << 20)) {
            String header = br.readLine();
            if (header == null || !header.startsWith("%%MatrixMarket matrix coordinate")) {
                throw new IOException("not a Matrix Market coordinate file: " + file);
            }
            boolean pattern = header.contains("pattern");
            boolean symmetric = header.contains("symmetric") || header.contains("hermitian");
            boolean skew = header.contains("skew-symmetric");
            String line = br.readLine();
            while (line != null && line.startsWith("%")) {
                line = br.readLine();
            }
            if (line == null) {
                throw new IOException("missing size line: " + file);
            }
            String[] sz = line.trim().split("\\s+");
            int rows = Integer.parseInt(sz[0]);
            int cols = Integer.parseInt(sz[1]);
            int entries = Integer.parseInt(sz[2]);
            int cap = symmetric ? entries * 2 : entries;
            int[] r = new int[cap];
            int[] c = new int[cap];
            double[] v = new double[cap];
            int k = 0;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '%') {
                    continue;
                }
                String[] t = line.trim().split("\\s+");
                int i = Integer.parseInt(t[0]) - 1;
                int j = Integer.parseInt(t[1]) - 1;
                double x = pattern ? 1.0 : Double.parseDouble(t[2]);
                r[k] = i;
                c[k] = j;
                v[k++] = x;
                if (symmetric && i != j) {
                    r[k] = j;
                    c[k] = i;
                    v[k++] = skew ? -x : x;
                }
            }
            return fromCoo(rows, cols, r, c, v, k);
        }
    }

    /** Transpose (rows sorted). */
    public Csr transpose() {
        int[] cnt = new int[cols + 1];
        for (int p = 0; p < nnz(); p++) {
            cnt[col[p] + 1]++;
        }
        for (int j = 0; j < cols; j++) {
            cnt[j + 1] += cnt[j];
        }
        int[] next = Arrays.copyOf(cnt, cols);
        int[] c = new int[(int) nnz()];
        double[] v = new double[(int) nnz()];
        for (int i = 0; i < rows; i++) {
            for (int p = rowPtr[i]; p < rowPtr[i + 1]; p++) {
                int q = next[col[p]]++;
                c[q] = i;
                v[q] = val[p];
            }
        }
        return new Csr(cols, rows, cnt, c, v);
    }
}
