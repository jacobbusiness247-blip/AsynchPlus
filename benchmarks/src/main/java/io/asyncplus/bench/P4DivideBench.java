package io.asyncplus.bench;

import io.asyncplus.projects.p4divide.*;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Project 4: CPU-bound divide and conquer. Merge sort of 4M ints; tree of 20,000 expensive leaves. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class P4DivideBench {
    @Param({"sequential", "plainJava", "asyncPlus"})
    public String impl;

    private Sorter sorter;
    private TreeEvaluator evaluator;
    private int[] source;
    private int[] work;
    private ExprTree tree;

    @Setup(Level.Trial)
    public void setup() {
        sorter = switch (impl) {
            case "sequential" -> new SequentialSorter();
            case "plainJava" -> new PlainJavaSorter();
            case "asyncPlus" -> new AsyncPlusSorter();
            default -> throw new IllegalArgumentException(impl);
        };
        evaluator = switch (impl) {
            case "sequential" -> new SequentialTreeEvaluator();
            case "plainJava" -> new PlainJavaTreeEvaluator();
            case "asyncPlus" -> new AsyncPlusTreeEvaluator();
            default -> throw new IllegalArgumentException(impl);
        };
        source = new Random(1).ints(4_000_000).toArray();
        work = new int[source.length];
        tree = ExprTree.random(20_000, 2_000, 7);
    }

    @Setup(Level.Invocation)
    public void copy() {
        System.arraycopy(source, 0, work, 0, source.length);
    }

    @Benchmark
    public int[] mergeSort() {
        sorter.sort(work);
        return work;
    }

    @Benchmark
    public long exprTree() {
        return evaluator.eval(tree);
    }
}
