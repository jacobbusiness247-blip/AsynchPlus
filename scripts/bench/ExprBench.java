import io.asyncplus.Async;
import io.asyncplus.Expr;
import io.asyncplus.fair.fine.Problems;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Expression-layer benchmark with a proper warm-up (FineBench's ASYNCPLUS_EXPR_SCALED runs a tiny
 * fib(22) 7 times and is too noisy to compare versions). Runs against any fairbench.jar:
 *   java -cp fairbench.jar scripts/bench/ExprBench.java <label>
 * Prints: label,cores,problem,median_ms,min_ms
 */
public class ExprBench {
    public static void main(String[] args) {
        String label = args.length > 0 ? args[0] : "run";
        int cores = Runtime.getRuntime().availableProcessors();
        int fibN = Integer.getInteger("fibN", 27);
        long fibExpect = Problems.fibSeq(fibN);
        time(label, cores, "fib(" + fibN + ")", () -> Problems.fibExpr(fibN).run(), fibExpect);

        Problems.Node tree = Problems.randomTree(1 << 18, 11L);
        long astExpect = Problems.evalSeq(tree);
        time(label, cores, "interpreter(2^18 leaves)", () -> Problems.evalExpr(tree).run(), astExpect);

        // 64 independent CPU leaves of ~0.2 ms each, combined with parList: the shape of a
        // data-parallel step written in AsyncPlus.
        List<Expr<Long>> leaves = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            int seed = i;
            leaves.add(Async.compute(() -> spin(seed, 200_000)));
        }
        long leafExpect = 0;
        for (int i = 0; i < 64; i++) {
            leafExpect += spin(i, 200_000);
        }
        time(label, cores, "64 CPU leaves", () -> Async.sum(leaves).run(), leafExpect);

        // Independent I/O inside a direct program: 32 calls of 5 ms each must overlap (~5 ms),
        // not run one after another (~160 ms).
        List<Expr<Long>> io = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            long v = i;
            io.add(Async.defer(() -> Async.call(() -> {
                Thread.sleep(5);
                return v;
            })));
        }
        time(label, cores, "32 overlapping 5ms I/O calls", () -> Async.sum(io).run(), 31L * 32 / 2);
    }

    static long spin(int seed, int n) {
        long x = seed * 0x9E3779B97F4A7C15L + 1;
        for (int i = 0; i < n; i++) {
            x ^= x << 13;
            x ^= x >>> 7;
            x ^= x << 17;
        }
        return x & 0xFFFF;
    }

    static void time(String label, int cores, String name, LongSupplier body, long expect) {
        int warm = 15, runs = 25;
        double[] ms = new double[runs];
        for (int i = 0; i < warm + runs; i++) {
            long t0 = System.nanoTime();
            long v = body.getAsLong();
            long t1 = System.nanoTime();
            if (v != expect) {
                throw new IllegalStateException(name + ": wrong result " + v + " != " + expect);
            }
            if (i >= warm) {
                ms[i - warm] = (t1 - t0) / 1e6;
            }
        }
        Arrays.sort(ms);
        System.out.printf("%s,%d,%s,%.2f,%.2f%n", label, cores, name, ms[runs / 2], ms[0]);
    }
}
