package io.asyncplus.fair.binarytrees;

import java.util.ArrayList;
import java.util.List;

/**
 * Benchmarks Game binary-trees (standard N = 21). Output lines must be identical in
 * every style. The only part that may run in parallel is the per-depth batches of
 * short-lived trees, as in the published multi-core programs.
 */
public interface BinaryTrees {
    int MIN_DEPTH = 4;

    List<String> run(int n) throws Exception;

    static int maxDepth(int n) {
        return Math.max(MIN_DEPTH + 2, n);
    }

    static int iterations(int maxDepth, int depth) {
        return 1 << (maxDepth - depth + MIN_DEPTH);
    }

    /** Checks {@code count} freshly built trees of {@code depth}. */
    static long checkBatch(int depth, int count) {
        long check = 0;
        for (int i = 0; i < count; i++) {
            check += TreeNode.bottomUp(depth).check();
        }
        return check;
    }

    static String depthLine(int depth, int iterations, long check) {
        return iterations + "\t trees of depth " + depth + "\t check: " + check;
    }

    /** Runs the whole program given a way to compute the per-depth check sums. */
    static List<String> assemble(int n, java.util.function.Function<int[], long[]> depthChecks) {
        int maxDepth = maxDepth(n);
        List<String> out = new ArrayList<>();
        out.add("stretch tree of depth " + (maxDepth + 1) + "\t check: " + TreeNode.bottomUp(maxDepth + 1).check());
        TreeNode longLived = TreeNode.bottomUp(maxDepth);
        int[] depths = depthsFor(maxDepth);
        long[] checks = depthChecks.apply(depths);
        for (int i = 0; i < depths.length; i++) {
            out.add(depthLine(depths[i], iterations(maxDepth, depths[i]), checks[i]));
        }
        out.add("long lived tree of depth " + maxDepth + "\t check: " + longLived.check());
        return out;
    }

    static int[] depthsFor(int maxDepth) {
        int count = (maxDepth - MIN_DEPTH) / 2 + 1;
        int[] d = new int[count];
        for (int i = 0; i < count; i++) {
            d[i] = MIN_DEPTH + 2 * i;
        }
        return d;
    }
}
