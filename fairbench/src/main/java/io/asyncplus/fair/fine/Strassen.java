package io.asyncplus.fair.fine;

import io.asyncplus.Parallel;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveTask;
import java.util.stream.IntStream;

/**
 * Strassen matrix multiplication (n a power of two, row-major double[]), written as plain
 * sequential code. Its seven products are independent: {@code @Parallel} makes the compiler step
 * run them as a balanced tree of parallel opportunities at every level of the recursion.
 */
public final class Strassen {
    private Strassen() {
    }

    static final int LEAF = 64;

    @Parallel
    public static double[] multiply(double[] a, double[] b, int n) {
        if (n <= LEAF) {
            return naive(a, b, n);
        }
        int h = n / 2;
        double[] a11 = quad(a, n, 0, 0);
        double[] a12 = quad(a, n, 0, 1);
        double[] a21 = quad(a, n, 1, 0);
        double[] a22 = quad(a, n, 1, 1);
        double[] b11 = quad(b, n, 0, 0);
        double[] b12 = quad(b, n, 0, 1);
        double[] b21 = quad(b, n, 1, 0);
        double[] b22 = quad(b, n, 1, 1);
        double[] m1 = multiply(add(a11, a22), add(b11, b22), h);
        double[] m2 = multiply(add(a21, a22), b11, h);
        double[] m3 = multiply(a11, sub(b12, b22), h);
        double[] m4 = multiply(a22, sub(b21, b11), h);
        double[] m5 = multiply(add(a11, a12), b22, h);
        double[] m6 = multiply(sub(a21, a11), add(b11, b12), h);
        double[] m7 = multiply(sub(a12, a22), add(b21, b22), h);
        return join(add(sub(add(m1, m4), m5), m7), add(m3, m5), add(m2, m4), add(sub(add(m1, m3), m2), m6), h);
    }

    /** Typical parallel version: the seven top-level products in a parallel stream, the rest sequential. */
    public static double[] multiplyTopLevel(double[] a, double[] b, int n) {
        int h = n / 2;
        double[] a11 = quad(a, n, 0, 0), a12 = quad(a, n, 0, 1), a21 = quad(a, n, 1, 0), a22 = quad(a, n, 1, 1);
        double[] b11 = quad(b, n, 0, 0), b12 = quad(b, n, 0, 1), b21 = quad(b, n, 1, 0), b22 = quad(b, n, 1, 1);
        double[][][] in = {
            {add(a11, a22), add(b11, b22)}, {add(a21, a22), b11}, {a11, sub(b12, b22)}, {a22, sub(b21, b11)},
            {add(a11, a12), b22}, {sub(a21, a11), add(b11, b12)}, {sub(a12, a22), add(b21, b22)}};
        double[][] m = IntStream.range(0, 7).parallel().mapToObj(i -> multiply(in[i][0], in[i][1], h))
                .toArray(double[][]::new);
        return join(add(sub(add(m[0], m[3]), m[4]), m[6]), add(m[2], m[4]), add(m[1], m[3]),
                add(sub(add(m[0], m[2]), m[1]), m[5]), h);
    }

    /** Expert version: fork/join at every level down to a tuned size, sequential below. */
    public static double[] multiplyForkJoin(double[] a, double[] b, int n, int cutoff, ForkJoinPool pool) {
        return pool.invoke(new Task(a, b, n, cutoff));
    }

    static final class Task extends RecursiveTask<double[]> {
        final double[] a;
        final double[] b;
        final int n;
        final int cutoff;

        Task(double[] a, double[] b, int n, int cutoff) {
            this.a = a;
            this.b = b;
            this.n = n;
            this.cutoff = cutoff;
        }

        @Override
        protected double[] compute() {
            if (n <= cutoff) {
                return multiply(a, b, n);
            }
            int h = n / 2;
            double[] a11 = quad(a, n, 0, 0), a12 = quad(a, n, 0, 1), a21 = quad(a, n, 1, 0), a22 = quad(a, n, 1, 1);
            double[] b11 = quad(b, n, 0, 0), b12 = quad(b, n, 0, 1), b21 = quad(b, n, 1, 0), b22 = quad(b, n, 1, 1);
            Task[] t = {
                new Task(add(a11, a22), add(b11, b22), h, cutoff), new Task(add(a21, a22), b11, h, cutoff),
                new Task(a11, sub(b12, b22), h, cutoff), new Task(a22, sub(b21, b11), h, cutoff),
                new Task(add(a11, a12), b22, h, cutoff), new Task(sub(a21, a11), add(b11, b12), h, cutoff),
                new Task(sub(a12, a22), add(b21, b22), h, cutoff)};
            invokeAll(t);
            double[] m1 = t[0].join(), m2 = t[1].join(), m3 = t[2].join(), m4 = t[3].join(), m5 = t[4].join(),
                    m6 = t[5].join(), m7 = t[6].join();
            return Strassen.join(add(sub(add(m1, m4), m5), m7), add(m3, m5), add(m2, m4),
                    add(sub(add(m1, m3), m2), m6), h);
        }
    }

    public static double[] naive(double[] a, double[] b, int n) {
        double[] c = new double[n * n];
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < n; k++) {
                double x = a[i * n + k];
                for (int j = 0; j < n; j++) {
                    c[i * n + j] += x * b[k * n + j];
                }
            }
        }
        return c;
    }

    static double[] quad(double[] m, int n, int qi, int qj) {
        int h = n / 2;
        double[] q = new double[h * h];
        for (int i = 0; i < h; i++) {
            System.arraycopy(m, (qi * h + i) * n + qj * h, q, i * h, h);
        }
        return q;
    }

    static double[] add(double[] x, double[] y) {
        double[] r = new double[x.length];
        for (int i = 0; i < r.length; i++) {
            r[i] = x[i] + y[i];
        }
        return r;
    }

    static double[] sub(double[] x, double[] y) {
        double[] r = new double[x.length];
        for (int i = 0; i < r.length; i++) {
            r[i] = x[i] - y[i];
        }
        return r;
    }

    static double[] join(double[] c11, double[] c12, double[] c21, double[] c22, int h) {
        int n = 2 * h;
        double[] c = new double[n * n];
        for (int i = 0; i < h; i++) {
            System.arraycopy(c11, i * h, c, i * n, h);
            System.arraycopy(c12, i * h, c, i * n + h, h);
            System.arraycopy(c21, i * h, c, (i + h) * n, h);
            System.arraycopy(c22, i * h, c, (i + h) * n + h, h);
        }
        return c;
    }

    public static double[] random(int n, long seed) {
        java.util.SplittableRandom r = new java.util.SplittableRandom(seed);
        double[] m = new double[n * n];
        for (int i = 0; i < m.length; i++) {
            m[i] = r.nextInt(-8, 9); // small integers: every algorithm gives exactly the same result
        }
        return m;
    }

    public static long checksum(double[] m) {
        long h = 0;
        for (int i = 0; i < m.length; i++) {
            h = h * 31 + (long) m[i];
        }
        return h;
    }
}
