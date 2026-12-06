package io.asyncplus.math;

import io.asyncplus.Par;
import io.asyncplus.math.big.BigMath;
import io.asyncplus.math.big.BigMath.Pqt;
import io.asyncplus.math.big.BigMathPar;
import io.asyncplus.math.big.ToomForkJoin;
import io.asyncplus.math.big.Trees;
import io.asyncplus.math.sparse.Csr;
import io.asyncplus.math.sparse.SpGemm;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ForkJoinPool;
import java.util.function.BinaryOperator;
import java.util.function.Supplier;
import org.ejml.data.DMatrixSparseCSC;

/**
 * Math library benchmark: sparse matrix multiply and huge-integer multiply, AsyncPlus against
 * standard Java libraries and expert Java. Run one JVM per core count (taskset +
 * -XX:ActiveProcessorCount). Prints CSV on stdout:
 * {@code cores,bench,input,style,median_ms,min_ms,tasks_created,check}.
 *
 * <p>Properties: {@code -Dbench=spgemm,bigmul,factorial,pi} (default all), {@code -Dstyles=A,B}
 * (default all), {@code -Dwarmup=2 -Druns=5}, {@code -Dmatrices=...} (comma list of generated
 * names or .mtx/.mtx.gz paths), {@code -Dbits=...}, {@code -Dfact=...}, {@code -Ddigits=...}.</p>
 */
public final class MathBench {
    static final int WARMUP = Integer.getInteger("warmup", 2);
    static final int RUNS = Integer.getInteger("runs", 5);
    static final String STYLES = System.getProperty("styles", "");
    static final String BENCH = System.getProperty("bench", "spgemm,bigmul,factorial,pi");

    public static void main(String[] args) throws Exception {
        int cores = Runtime.getRuntime().availableProcessors();
        Par.setParallelism(cores);
        Par.setPolicy(Par.Policy.LAZY);
        SpGemm.setEjmlThreads(cores);
        ForkJoinPool pool = new ForkJoinPool(cores);
        System.out.println("cores,bench,input,style,median_ms,min_ms,tasks_created,check");
        for (String b : BENCH.split(",")) {
            switch (b.trim()) {
                case "spgemm" -> spgemm(cores, pool);
                case "bigmul" -> bigmul(cores, pool);
                case "factorial" -> factorial(cores, pool);
                case "pi" -> pi(cores, pool);
                case "" -> { }
                default -> throw new IllegalArgumentException("unknown bench " + b);
            }
        }
        pool.shutdown();
    }

    // ------------------------------------------------------------------ sparse

    static final String DEFAULT_MATRICES =
            "rmat-s16-a25,rmat-s16-a45,rmat-s16-a57,rmat-s16-a45-ordered,rmat-s16-a57-ordered,grid2d-700,grid3d-80";

    static Csr matrix(String name) throws Exception {
        if (name.endsWith(".mtx") || name.endsWith(".mtx.gz")) {
            return Csr.readMatrixMarket(Path.of(name));
        }
        String[] p = name.split("-");
        return switch (p[0]) {
            case "rmat" -> Csr.rmat(Integer.parseInt(p[1].substring(1)), Integer.getInteger("edgeFactor", 16),
                    Integer.parseInt(p[2].substring(1)) / 100.0, 42, !(p.length > 3 && p[3].equals("ordered")));
            case "grid2d" -> Csr.grid(Integer.parseInt(p[1]), 2);
            case "grid3d" -> Csr.grid(Integer.parseInt(p[1]), 3);
            default -> throw new IllegalArgumentException("unknown matrix " + name);
        };
    }

    static void spgemm(int cores, ForkJoinPool pool) throws Exception {
        for (String name : System.getProperty("matrices", DEFAULT_MATRICES).split(",")) {
            Csr a = matrix(name.trim());
            String input = Path.of(name.trim()).getFileName().toString().replaceAll("\\.mtx(\\.gz)?$", "");
            // A * A for square matrices, A * A^T otherwise
            Csr b = a.rows() == a.cols() ? a : a.transpose();
            long[] rf = a.rowFlops(b);
            long flops = Arrays.stream(rf).sum();
            long maxRow = Arrays.stream(rf).max().orElse(0);
            Csr ref0 = SpGemm.sequential(a, b);
            System.err.printf("%s: %d rows, nnz(A) %d, multiply-adds %d, heaviest row %.2f%% of them, nnz(C) %d%n",
                    input, a.rows(), a.nnz(), flops, 100.0 * maxRow / Math.max(1, flops), ref0.nnz());
            // keep only the fingerprint: products can take gigabytes. Generated inputs have small
            // integer values, so the sums in it are exact whatever the order of additions.
            String expect = ref0.fingerprint();
            ref0 = null;
            Map<String, Supplier<Csr>> styles = new LinkedHashMap<>();
            styles.put("SEQUENTIAL", () -> SpGemm.sequential(a, b));
            DMatrixSparseCSC at = SpGemm.toEjmlTransposed(a);
            DMatrixSparseCSC bt = SpGemm.toEjmlTransposed(b);
            styles.put("EJML", () -> SpGemm.ejml(at, bt));
            styles.put("EJML_MT", () -> SpGemm.ejmlMt(at, bt));
            styles.put("PARALLEL_STREAM", () -> SpGemm.parallelStream(a, b));
            for (int c : new int[] {1, 4, 16}) {
                styles.put("EXPERT_BALANCED_C" + c, () -> SpGemm.balanced(a, b, pool, c));
            }
            styles.put("ASYNCPLUS", () -> SpGemm.asyncPlus(a, b));
            for (var e : styles.entrySet()) {
                if (!want(e.getKey())) {
                    continue;
                }
                Supplier<Csr> run = e.getValue();
                boolean asp = e.getKey().startsWith("ASYNCPLUS");
                time(cores, "spgemm", input, e.getKey(), () -> {
                    Csr c = run.get();
                    return c.fingerprint().equals(expect) ? "ok" : "MISMATCH";
                }, asp);
            }
        }
    }

    // ------------------------------------------------------------------ BigInteger

    static Map<String, BinaryOperator<BigInteger>> multiplies() {
        Map<String, BinaryOperator<BigInteger>> m = new LinkedHashMap<>();
        m.put("JDK_MULTIPLY", BigInteger::multiply);
        m.put("JDK_PARALLEL_MULTIPLY", BigInteger::parallelMultiply);
        m.put("TOOM_SEQUENTIAL", BigMath::mul);
        m.put("TOOM_FORKJOIN", ToomForkJoin::mul);
        return m;
    }

    static void bigmul(int cores, ForkJoinPool pool) {
        String bitsList = System.getProperty("bits", "1048576,4194304,16777216");
        for (String bs : bitsList.split(",")) {
            int bits = Integer.parseInt(bs.trim());
            Random rnd = new Random(bits);
            BigInteger x = new BigInteger(bits, rnd).setBit(bits - 1);
            BigInteger y = new BigInteger(bits, rnd).setBit(bits - 1);
            BigInteger ref = x.multiply(y);
            String input = "bits=" + bits;
            for (var e : multiplies().entrySet()) {
                if (want(e.getKey())) {
                    BinaryOperator<BigInteger> f = e.getValue();
                    boolean inPool = !e.getKey().equals("JDK_MULTIPLY") && !e.getKey().equals("TOOM_SEQUENTIAL");
                    // parallel multiplies run inside the benchmark's pool of `cores` workers
                    time(cores, "bigmul", input, e.getKey(),
                            () -> check(inPool ? pool.submit(() -> f.apply(x, y)).join() : f.apply(x, y), ref), false);
                }
            }
            if (want("ASYNCPLUS")) {
                time(cores, "bigmul", input, "ASYNCPLUS", () -> check(Par.run(() -> BigMathPar.mul(x, y)), ref), true);
            }
        }
    }

    static String check(Object got, Object expect) {
        return got.equals(expect) ? "ok" : "MISMATCH";
    }

    static void factorial(int cores, ForkJoinPool pool) {
        for (String ns : System.getProperty("fact", "200000,1000000").split(",")) {
            int n = Integer.parseInt(ns.trim());
            BigInteger ref = Trees.product(1, n + 1, BigInteger::multiply);
            String input = "n=" + n;
            int cutoff = Integer.getInteger("treeCutoff", Math.max(treeCutoff(n, cores), 64));
            for (var e : multiplies().entrySet()) {
                BinaryOperator<BigInteger> f = e.getValue();
                if (want("SEQ_TREE+" + e.getKey())) {
                    time(cores, "factorial", input, "SEQ_TREE+" + e.getKey(),
                            () -> check(pool.submit(() -> Trees.product(1, n + 1, f)).join(), ref), false);
                }
                if (!e.getKey().equals("TOOM_SEQUENTIAL") && want("FJ_TREE+" + e.getKey())) {
                    time(cores, "factorial", input, "FJ_TREE+" + e.getKey(),
                            () -> check(pool.invoke(new Trees.ProductTask(1, n + 1, cutoff, f)), ref), false);
                }
            }
            if (want("ASYNCPLUS")) {
                time(cores, "factorial", input, "ASYNCPLUS",
                        () -> check(Par.run(() -> BigMathPar.product(1, n + 1)), ref), true);
            }
        }
    }

    /** Fork/join tree cutoff: about 16 leaf tasks per core, the usual fork/join rule of thumb. */
    static int treeCutoff(int n, int cores) {
        return n / (16 * cores);
    }

    static void pi(int cores, ForkJoinPool pool) {
        for (String ds : System.getProperty("digits", "1000000,4000000").split(",")) {
            int digits = Integer.parseInt(ds.trim());
            long terms = BigMath.terms(digits);
            Pqt ref = Trees.split(0, terms, BigInteger::multiply);
            BigInteger piRef = BigMath.piDigits(ref, digits, BigInteger::multiply);
            String head = piRef.toString().substring(0, 20);
            if (!head.equals("31415926535897932384")) {
                throw new IllegalStateException("pi check failed: " + head);
            }
            String input = "digits=" + digits;
            long cutoff = Long.getLong("treeCutoff", Math.max(terms / (16L * cores), 16));
            for (var e : multiplies().entrySet()) {
                BinaryOperator<BigInteger> f = e.getValue();
                if (want("SEQ_TREE+" + e.getKey())) {
                    time(cores, "pi_split", input, "SEQ_TREE+" + e.getKey(),
                            () -> check(pool.submit(() -> Trees.split(0, terms, f)).join(), ref), false);
                }
                if (!e.getKey().equals("TOOM_SEQUENTIAL") && want("FJ_TREE+" + e.getKey())) {
                    time(cores, "pi_split", input, "FJ_TREE+" + e.getKey(),
                            () -> check(pool.invoke(new Trees.SplitTask(0, terms, cutoff, f)), ref), false);
                }
            }
            if (want("ASYNCPLUS")) {
                time(cores, "pi_split", input, "ASYNCPLUS", () -> check(Par.run(() -> BigMathPar.split(0, terms)), ref),
                        true);
            }
            // the final square root and division: one thread in the JDK whatever the style
            if (STYLES.contains("PI_FINAL")) {
                time(cores, "pi_final", input, "JDK_SQRT_DIVIDE",
                        () -> check(BigMath.piDigits(ref, digits, BigInteger::parallelMultiply), piRef), false);
            }
        }
    }

    // ------------------------------------------------------------------ harness

    static boolean want(String style) {
        if (STYLES.isEmpty()) {
            return true;
        }
        for (String s : STYLES.split(",")) {
            if (style.equals(s.trim()) || (s.endsWith("*") && style.startsWith(s.substring(0, s.length() - 1)))) {
                return true;
            }
        }
        return false;
    }

    static void time(int cores, String bench, String input, String style, Supplier<String> body, boolean asyncPlus) {
        String check = "ok";
        for (int i = 0; i < WARMUP; i++) {
            String c = body.get();
            if (!c.equals("ok")) {
                check = c;
            }
        }
        double[] ms = new double[RUNS];
        long tasks = 0;
        for (int i = 0; i < RUNS; i++) {
            System.gc();
            if (asyncPlus) {
                Par.resetTasksCreated();
            }
            long t0 = System.nanoTime();
            String c = body.get();
            ms[i] = (System.nanoTime() - t0) / 1e6;
            if (asyncPlus) {
                tasks += Par.tasksCreated();
            }
            if (!c.equals("ok")) {
                check = c;
            }
        }
        double[] s = ms.clone();
        Arrays.sort(s);
        System.out.printf("%d,%s,%s,%s,%.2f,%.2f,%s,%s%n", cores, bench, input, style, s[s.length / 2], s[0],
                asyncPlus ? Long.toString(tasks / RUNS) : "", check);
        System.out.flush();
    }
}
