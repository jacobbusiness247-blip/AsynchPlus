package io.asyncplus.showcase;

import static io.asyncplus.Async.compute;
import static io.asyncplus.Async.defer;
import static io.asyncplus.Async.parList;

import io.asyncplus.Expr;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

/**
 * A spreadsheet recalculation engine, the kind inside Apache POI or Excel: a workbook is a
 * graph of formula ranges, and recalculation must evaluate every range after the ranges it
 * reads. The workbook here is a loan portfolio model: for each block of loans, a 360-month
 * amortisation schedule (each month reads the previous month), monthly portfolio totals (each
 * reads every block's month), and yearly and scenario summaries on top.
 *
 * <ul>
 *   <li>Sequential: evaluate ranges in dependency order (what POI's evaluator does).</li>
 *   <li>Level-parallel: a typical parallel engine - compute the dependency depth of every
 *       range, then evaluate one depth level at a time with a parallel stream (a barrier
 *       after each level).</li>
 *   <li>AsyncPlus dataflow: every range is a shared expression that starts as soon as the
 *       ranges it reads are done; no levels, no barriers. The engine code is the definition
 *       of the graph itself.</li>
 * </ul>
 */
public final class SheetShowcase {
    static final int LOANS_PER_BLOCK = 128;

    /** One formula range: LOANS_PER_BLOCK cells computed by one formula from its inputs. */
    static final class Range {
        final int id;
        final int[] deps;
        final Formula f;
        double[] value;

        Range(int id, int[] deps, Formula f) {
            this.id = id;
            this.deps = deps;
            this.f = f;
        }
    }

    @FunctionalInterface
    interface Formula {
        double[] eval(double[][] inputs);
    }

    final List<Range> ranges = new ArrayList<>();
    final int[] outputs;

    private Range add(int[] deps, Formula f) {
        Range r = new Range(ranges.size(), deps, f);
        ranges.add(r);
        return r;
    }

    /** Builds the loan model: {@code blocks} blocks of loans, {@code months} months. */
    SheetShowcase(int blocks, int months) {
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(1);
        int[] terms = new int[blocks];
        Range[] last = new Range[blocks];
        Range[][] byMonth = new Range[months][blocks];
        for (int b = 0; b < blocks; b++) {
            double[] principal = new double[LOANS_PER_BLOCK];
            double[] rate = new double[LOANS_PER_BLOCK];
            for (int i = 0; i < LOANS_PER_BLOCK; i++) {
                principal[i] = 50_000 + rnd.nextDouble() * 450_000;
                rate[i] = 0.02 + rnd.nextDouble() * 0.06;
            }
            // mixed portfolio: 30-, 15-, 10- and 5-year loans
            terms[b] = new int[] {months, months / 2, months / 3, months / 6}[b % 4];
            Range input = add(new int[0], in -> concat(principal, rate));
            Range prev = input;
            for (int t = 0; t < terms[b]; t++) {
                int month = t;
                int term = terms[b];
                Range cur = add(new int[] {prev.id, input.id}, in -> amortise(in[0], in[1], month, term));
                byMonth[t][b] = cur;
                prev = cur;
            }
            last[b] = prev;
        }
        // monthly portfolio interest totals (read every block still running that month)
        List<Integer> totals = new ArrayList<>();
        for (int t = 0; t < months; t++) {
            int[] deps = Arrays.stream(byMonth[t]).filter(java.util.Objects::nonNull).mapToInt(r -> r.id).toArray();
            totals.add(add(deps, SheetShowcase::totalInterest).id);
        }
        // yearly summaries, then 64 rate scenarios over the yearly figures
        List<Integer> years = new ArrayList<>();
        for (int y = 0; y < months / 12; y++) {
            years.add(add(totals.subList(y * 12, y * 12 + 12).stream().mapToInt(Integer::intValue).toArray(),
                    SheetShowcase::sumAll).id);
        }
        int[] yearIds = years.stream().mapToInt(Integer::intValue).toArray();
        List<Integer> outs = new ArrayList<>();
        for (int s = 0; s < 64; s++) {
            double shock = -0.02 + s * 0.04 / 63;
            outs.add(add(yearIds, in -> npvScenario(in, shock)).id);
        }
        for (Range r : last) {
            outs.add(r.id);
        }
        outputs = outs.stream().mapToInt(Integer::intValue).toArray();
    }

    // ------------------------------------------------------------------ formulas

    static double[] concat(double[] a, double[] b) {
        double[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** state = [balance..., interestPaid...]; a prepayment model makes each cell cost ~50 ns. */
    static double[] amortise(double[] prev, double[] input, int month, int term) {
        int n = LOANS_PER_BLOCK;
        double[] out = new double[2 * n];
        for (int i = 0; i < n; i++) {
            double balance = prev[i];
            double r = input[n + i] / 12;
            int left = term - month;
            double payment = balance * r / (1 - Math.pow(1 + r, -left));
            double interest = balance * r;
            double prepay = balance * 0.002 * Math.exp(-0.01 * month) * (1 + Math.sin(i + month) * 0.5);
            out[i] = Math.max(0, balance + interest - payment - prepay);
            out[n + i] = interest;
        }
        return out;
    }

    static double[] totalInterest(double[][] in) {
        double s = 0;
        for (double[] block : in) {
            for (int i = LOANS_PER_BLOCK; i < block.length; i++) {
                s += block[i];
            }
        }
        return new double[] {s};
    }

    static double[] sumAll(double[][] in) {
        double s = 0;
        for (double[] v : in) {
            s += v[0];
        }
        return new double[] {s};
    }

    static double[] npvScenario(double[][] years, double shock) {
        double npv = 0;
        for (int k = 0; k < 2000; k++) { // Monte Carlo paths of the discount rate
            double rate = 0.04 + shock + 0.01 * Math.sin(k * 0.37);
            double disc = 1;
            for (double[] y : years) {
                disc /= 1 + rate;
                npv += y[0] * disc;
            }
        }
        return new double[] {npv / 2000};
    }

    double[][] inputsOf(Range r) {
        double[][] in = new double[r.deps.length][];
        for (int i = 0; i < in.length; i++) {
            in[i] = ranges.get(r.deps[i]).value;
        }
        return in;
    }

    void reset() {
        for (Range r : ranges) {
            r.value = null;
        }
    }

    double checksum() {
        double s = 0;
        for (int o : outputs) {
            for (double v : ranges.get(o).value) {
                s += v;
            }
        }
        return s;
    }

    // ------------------------------------------------------------------ engines

    /** Ranges are created after their inputs, so id order is a dependency order. */
    double sequential() {
        reset();
        for (Range r : ranges) {
            r.value = r.f.eval(inputsOf(r));
        }
        return checksum();
    }

    int[][] levels;

    double levelParallel() {
        if (levels == null) {
            int[] depth = new int[ranges.size()];
            int max = 0;
            for (Range r : ranges) {
                for (int d : r.deps) {
                    depth[r.id] = Math.max(depth[r.id], depth[d] + 1);
                }
                max = Math.max(max, depth[r.id]);
            }
            List<List<Integer>> lv = new ArrayList<>();
            for (int i = 0; i <= max; i++) {
                lv.add(new ArrayList<>());
            }
            for (Range r : ranges) {
                lv.get(depth[r.id]).add(r.id);
            }
            levels = lv.stream().map(l -> l.stream().mapToInt(Integer::intValue).toArray()).toArray(int[][]::new);
        }
        reset();
        for (int[] level : levels) {
            Arrays.stream(level).parallel().forEach(id -> {
                Range r = ranges.get(id);
                r.value = r.f.eval(inputsOf(r));
            });
        }
        return checksum();
    }

    Expr<List<double[]>> program;

    /**
     * The workbook as one AsyncPlus expression, built once (expressions are reusable values,
     * like the levels the level-parallel engine computes once) and evaluated per recalculation.
     */
    double asyncPlus() {
        if (program == null) {
            program = buildProgram();
        }
        reset();
        program.run();
        return checksum();
    }

    Expr<List<double[]>> buildProgram() {
        List<Expr<double[]>> exprs = new ArrayList<>(ranges.size());
        for (Range r : ranges) {
            List<Expr<double[]>> deps = new ArrayList<>();
            for (int d : r.deps) {
                deps.add(exprs.get(d));
            }
            Expr<double[]> e = deps.isEmpty() ? compute(() -> r.value = r.f.eval(new double[0][]))
                    : parList(deps).then(in -> compute(() -> r.value = r.f.eval(in.toArray(double[][]::new))));
            exprs.add(e.shared());
        }
        return parList(IntStream.of(outputs).mapToObj(exprs::get).toList());
    }

    static void run() {
        int blocks = Integer.getInteger("sheetBlocks", 128);
        SheetShowcase sheet = new SheetShowcase(blocks, 360);
        double ref = sheet.sequential();
        String p = "spreadsheet recalc (" + sheet.ranges.size() + " formula ranges, "
                + sheet.ranges.size() * (long) LOANS_PER_BLOCK + " cells)";
        Bench.time(p, "SEQUENTIAL_POI_STYLE", sheet::sequential, v -> v == ref, "");
        Bench.time(p, "LEVEL_PARALLEL_STREAMS", sheet::levelParallel, v -> Math.abs(v - ref) <= 1e-6 * Math.abs(ref), "");
        Bench.time(p, "ASYNCPLUS_DATAFLOW", sheet::asyncPlus, v -> Math.abs(v - ref) <= 1e-6 * Math.abs(ref), "");
    }
}
