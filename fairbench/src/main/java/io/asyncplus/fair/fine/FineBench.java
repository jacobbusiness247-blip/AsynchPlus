package io.asyncplus.fair.fine;

import io.asyncplus.Par;
import io.asyncplus.fair.common.ThreadUsage;
import io.asyncplus.fair.fine.Problems.Node;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Fine-grained parallelism benchmark: does exposing every opportunity (AsyncPlus Par) beat
 * the Java people actually write (sequential, or a fixed pool of 16 threads with a coarse
 * split), and how close does it get to expert fork/join with a tuned cutoff?
 *
 * <p>Run once per core count (taskset + -XX:ActiveProcessorCount). Prints CSV: median of 5
 * timed runs after 2 warm-up runs, and the number of real tasks each style created.</p>
 */
public final class FineBench {
    static final int FIB_N = Integer.getInteger("fib", 38);
    static final int QUEENS_N = Integer.getInteger("queens", 14);
    static final int AST_LEAVES = Integer.getInteger("ast", 1 << 22);
    static final int SORT_N = Integer.getInteger("sort", 1 << 23);
    static final String ONLY = System.getProperty("only", "");

    record Style(String name, Fork fork, Par.Policy policy, LongSupplier tasks, Runnable resetTasks) {
    }

    public static void main(String[] args) {
        int cores = Runtime.getRuntime().availableProcessors();
        Fork.Typical typical = new Fork.Typical(16, 4);
        Fork.ForkJoin fj = new Fork.ForkJoin(cores);
        Par.setParallelism(cores);
        Style seqFork = new Style("SEQ_VIA_FORK", Fork.SEQ, null, () -> 0, () -> { });
        Style typ = new Style("TYPICAL_16_THREADS", typical, null, typical.tasks::sum, typical.tasks::reset);
        Style expert = new Style("EXPERT_FJ_CUTOFF", fj, null, fj.tasks::sum, fj.tasks::reset);
        Style naive = new Style("FJ_NO_CUTOFF", fj, null, fj.tasks::sum, fj.tasks::reset);
        Style none = new Style("ASYNCPLUS_PAR_NONE", Fork.PAR, Par.Policy.NONE, Par::tasksCreated, Par::resetTasksCreated);
        Style lazy = new Style("ASYNCPLUS_PAR_LAZY", Fork.PAR, Par.Policy.LAZY, Par::tasksCreated, Par::resetTasksCreated);
        Style beat = new Style("ASYNCPLUS_PAR_HEARTBEAT", Fork.PAR, Par.Policy.HEARTBEAT, Par::tasksCreated, Par::resetTasksCreated);
        Style split = new Style("ASYNCPLUS_PAR_SPLIT", Fork.PAR, Par.Policy.SPLIT, Par::tasksCreated, Par::resetTasksCreated);
        io.asyncplus.ParFj.setParallelism(cores);
        Style fjLazy = new Style("ASYNCPLUS_PARFJ_LAZY", Fork.PAR_FJ, null, io.asyncplus.ParFj::tasksCreated,
                io.asyncplus.ParFj::resetTasksCreated);
        Style eager = new Style("ASYNCPLUS_PAR_EAGER", Fork.PAR, Par.Policy.EAGER, Par::tasksCreated, Par::resetTasksCreated);

        System.err.println("scheduler: " + Par.scheduler().topology());
        System.out.println("cores,problem,style,median_ms,min_ms,tasks_created,peak_busy_threads,mean_busy_threads,threads_that_worked,check");

        if (ONLY.isEmpty() || ONLY.contains("fib")) {
            int n = FIB_N;
            long expect = Problems.fibSeq(n);
            if (want("SEQUENTIAL")) time(cores, "fib", "SEQUENTIAL", () -> Problems.fibSeq(n), expect, () -> 0, () -> { });
            for (Style s : styles(typ, expert, naive, none, lazy, beat, split, eager, fjLazy)) {
                int cutoff = s == typ ? n - 3 : s == expert ? 20 : 0;
                run(cores, "fib", s, () -> Problems.fib(s.fork, n, cutoff), expect);
            }
            if (want("ASYNCPLUS_PAR_DIRECT")) {
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "fib", "ASYNCPLUS_PAR_DIRECT", () -> Par.run(() -> Problems.fibPar(n)), expect,
                        Par::tasksCreated, Par::resetTasksCreated);
            }
            if (want("ASYNCPLUS_COMPILED")) {
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "fib", "ASYNCPLUS_COMPILED", () -> Par.run(() -> PlainPar.fib(n)), expect,
                        Par::tasksCreated, Par::resetTasksCreated);
            }
            if (want("ASYNCPLUS_EXPR_SCALED")) exprFib(cores, n);
        }
        if (ONLY.isEmpty() || ONLY.contains("queens")) {
            int n = QUEENS_N;
            long expect = Problems.queensSeq(n, 0, 0, 0, 0);
            if (want("SEQUENTIAL")) time(cores, "queens", "SEQUENTIAL", () -> Problems.queensSeq(n, 0, 0, 0, 0), expect, () -> 0, () -> { });
            // Plain.queens is the naive column loop a developer writes first; SEQUENTIAL above is the
            // tuned bit-trick version. The compiled style starts from Plain, so it is compared to both.
            if (want("SEQUENTIAL_PLAIN")) time(cores, "queens", "SEQUENTIAL_PLAIN", () -> Plain.queens(n, 0, 0, 0, 0), expect, () -> 0, () -> { });
            if (want("ASYNCPLUS_COMPILED")) {
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "queens", "ASYNCPLUS_COMPILED", () -> Par.run(() -> PlainPar.queens(n, 0, 0, 0, 0)), expect,
                        Par::tasksCreated, Par::resetTasksCreated);
            }
            if (want("ASYNCPLUS_COMPILED_BITS")) {
                // the tuned bitmask loop (same code as SEQUENTIAL) marked @Parallel
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "queens", "ASYNCPLUS_COMPILED_BITS", () -> Par.run(() -> PlainPar.queensBits(n, 0, 0, 0, 0)), expect,
                        Par::tasksCreated, Par::resetTasksCreated);
            }
            if (want("TYPICAL_PARALLEL_STREAM")) time(cores, "queens", "TYPICAL_PARALLEL_STREAM", () -> Problems.queensTopLevelStream(n), expect, () -> 0, () -> { });
            for (Style s : styles(typ, expert, naive, none, lazy, beat, split, eager, fjLazy)) {
                int cutoffRow = s == typ ? 1 : s == expert ? 4 : 0;
                run(cores, "queens", s, () -> Problems.queens(s.fork, n, cutoffRow), expect);
            }
        }
        if (ONLY.isEmpty() || ONLY.contains("ast")) {
            Node tree = Problems.randomTree(AST_LEAVES, 11L);
            long expect = Problems.evalSeq(tree);
            if (want("SEQUENTIAL")) time(cores, "interpreter", "SEQUENTIAL", () -> Problems.evalSeq(tree), expect, () -> 0, () -> { });
            for (Style s : styles(typ, expert, naive, none, lazy, beat, split, eager, fjLazy)) {
                int cutoff = s == typ ? tree.size / 16 : s == expert ? 4096 : 0;
                run(cores, "interpreter", s, () -> Problems.eval(s.fork, tree, cutoff), expect);
            }
            if (want("ASYNCPLUS_PAR_DIRECT")) {
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "interpreter", "ASYNCPLUS_PAR_DIRECT", () -> Par.run(() -> Problems.evalPar(tree)), expect,
                        Par::tasksCreated, Par::resetTasksCreated);
            }
            if (want("ASYNCPLUS_COMPILED")) {
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "interpreter", "ASYNCPLUS_COMPILED", () -> Par.run(() -> PlainPar.eval(tree)), expect,
                        Par::tasksCreated, Par::resetTasksCreated);
            }
            if (want("ASYNCPLUS_COMPILED_LOCALS")) {
                // the same interpreter written with two local variables (Plain.weight)
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "interpreter", "ASYNCPLUS_COMPILED_LOCALS", () -> Par.run(() -> PlainPar.weight(tree)), expect,
                        Par::tasksCreated, Par::resetTasksCreated);
            }
            if (want("ASYNCPLUS_EXPR_SCALED")) exprAst(cores);
        }
        if (ONLY.isEmpty() || ONLY.contains("sort")) {
            int[] data = Problems.randomInts(SORT_N, 5L);
            int[] sorted = data.clone();
            Arrays.sort(sorted);
            long expect = Arrays.hashCode(sorted);
            int[] work = new int[SORT_N];
            int[] tmp = new int[SORT_N];
            if (want("SEQUENTIAL")) time(cores, "mergesort", "SEQUENTIAL", () -> {
                System.arraycopy(data, 0, work, 0, SORT_N);
                Problems.sortSeq(work, tmp, 0, SORT_N);
                return (long) Arrays.hashCode(work);
            }, expect, () -> 0, () -> { });
            if (want("ASYNCPLUS_COMPILED")) {
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "mergesort", "ASYNCPLUS_COMPILED", () -> {
                    System.arraycopy(data, 0, work, 0, SORT_N);
                    Par.run(() -> {
                        PlainPar.sort(work, tmp, 0, SORT_N);
                        return null;
                    });
                    return (long) Arrays.hashCode(work);
                }, expect, Par::tasksCreated, Par::resetTasksCreated);
            }
            for (Style s : styles(typ, expert, naive, none, lazy, beat, split, eager, fjLazy)) {
                int cutoff = s == typ ? SORT_N / 16 : s == expert ? 8192 : 0;
                run(cores, "mergesort", s, () -> {
                    System.arraycopy(data, 0, work, 0, SORT_N);
                    s.fork.run(() -> Problems.sort(s.fork, work, tmp, 0, SORT_N, cutoff));
                    return (long) Arrays.hashCode(work);
                }, expect);
            }
        }
        if (ONLY.isEmpty() || ONLY.contains("strassen")) {
            int n = Integer.getInteger("strassen", 1024);
            double[] a = Strassen.random(n, 1L);
            double[] b = Strassen.random(n, 2L);
            long expect = Strassen.checksum(Strassen.multiply(a, b, n));
            if (want("SEQUENTIAL")) time(cores, "strassen", "SEQUENTIAL", () -> Strassen.checksum(Strassen.multiply(a, b, n)),
                    expect, () -> 0, () -> { });
            if (want("TYPICAL_PARALLEL_STREAM")) time(cores, "strassen", "TYPICAL_PARALLEL_STREAM",
                    () -> Strassen.checksum(Strassen.multiplyTopLevel(a, b, n)), expect, () -> 0, () -> { });
            if (want("EXPERT_FJ_CUTOFF")) {
                java.util.concurrent.ForkJoinPool pool = new java.util.concurrent.ForkJoinPool(cores);
                time(cores, "strassen", "EXPERT_FJ_CUTOFF", () -> Strassen.checksum(Strassen.multiplyForkJoin(a, b, n, 128, pool)),
                        expect, () -> 0, () -> { });
            }
            if (want("ASYNCPLUS_COMPILED")) {
                Par.setPolicy(Par.Policy.LAZY);
                time(cores, "strassen", "ASYNCPLUS_COMPILED", () -> Strassen.checksum(Par.run(() -> StrassenPar.multiply(a, b, n))),
                        expect, Par::tasksCreated, Par::resetTasksCreated);
            }
        }
        System.exit(0);
    }

    static boolean want(String name) {
        String w = System.getProperty("styles", "");
        return w.isEmpty() ? !name.endsWith("SPLIT") : Arrays.asList(w.split(",")).contains(name);
    }

    static List<Style> styles(Style... all) {
        // SPLIT (fork the current call when the deque is empty) is 10-80x slower than LAZY
        // here, so it only runs when asked for by name.
        return Arrays.stream(all).filter(s -> want(s.name)).toList();
    }

    static void run(int cores, String problem, Style s, Supplier<Long> body, long expect) {
        if (s.policy != null) {
            Par.setPolicy(s.policy);
        }
        Supplier<Long> rooted = problem.equals("mergesort") ? body : () -> s.fork.run(body);
        time(cores, problem, s.name, rooted, expect, s.tasks, s.resetTasks);
    }

    static void time(int cores, String problem, String style, Supplier<Long> body, long expect,
                     LongSupplier tasks, Runnable resetTasks) {
        List<Double> ms = new ArrayList<>();
        long taskCount = 0;
        boolean ok = true;
        for (int i = 0; i < 7; i++) {
            resetTasks.run();
            long t0 = System.nanoTime();
            long v = body.get();
            double d = (System.nanoTime() - t0) / 1e6;
            ok &= v == expect;
            if (i >= 2) {
                ms.add(d);
                taskCount = tasks.getAsLong();
            }
        }
        ms.sort(null);
        // One extra run, untimed, with the thread-usage sampler on (it costs a little CPU).
        ThreadUsage.Result u;
        try (ThreadUsage tu = new ThreadUsage(1.0)) {
            body.get();
            u = tu.result();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        System.out.printf("%d,%s,%s,%.1f,%.1f,%d,%d,%.2f,%d,%s%n", cores, problem, style, ms.get(2), ms.get(0),
                taskCount, u.peakBusy(), u.meanBusy(), u.threadsThatWorked(), ok ? "ok" : "WRONG");
    }

    /** AsyncPlus expressions as before Par: measured on a smaller instance, scaled by call count. */
    static void exprFib(int cores, int n) {
        int small = 22;
        long expect = Problems.fibSeq(small);
        List<Double> ms = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            long t0 = System.nanoTime();
            long v = Problems.fibExpr(small).run();
            if (v != expect) {
                throw new IllegalStateException("wrong");
            }
            if (i >= 2) {
                ms.add((System.nanoTime() - t0) / 1e6);
            }
        }
        ms.sort(null);
        double scale = (double) Problems.fibCalls(n) / Problems.fibCalls(small);
        System.out.printf("%d,fib,ASYNCPLUS_EXPR_SCALED,%.1f,%.1f,%d,,,,scaled from fib(%d)%n", cores, ms.get(2) * scale,
                ms.get(0) * scale, Problems.fibCalls(n), small);
    }

    static void exprAst(int cores) {
        int small = 1 << 15;
        Node tree = Problems.randomTree(small, 11L);
        long expect = Problems.evalSeq(tree);
        List<Double> ms = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            long t0 = System.nanoTime();
            long v = Problems.evalExpr(tree).run();
            if (v != expect) {
                throw new IllegalStateException("wrong");
            }
            if (i >= 2) {
                ms.add((System.nanoTime() - t0) / 1e6);
            }
        }
        ms.sort(null);
        double scale = (double) AST_LEAVES / small;
        System.out.printf("%d,interpreter,ASYNCPLUS_EXPR_SCALED,%.1f,%.1f,%d,,,,scaled from %d leaves%n", cores,
                ms.get(2) * scale, ms.get(0) * scale, 2L * AST_LEAVES - 1, small);
    }
}
