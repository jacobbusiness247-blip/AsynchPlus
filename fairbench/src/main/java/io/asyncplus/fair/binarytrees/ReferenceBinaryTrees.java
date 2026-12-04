package io.asyncplus.fair.binarytrees;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Reference approach: the structure of the fast multi-core Java programs published on
 * the Benchmarks Game (one task per depth on a fixed pool sized to the CPU count, results
 * written into an array, then awaitTermination). Written independently here, not copied.
 */
public final class ReferenceBinaryTrees implements BinaryTrees {
    @Override
    public List<String> run(int n) throws Exception {
        int maxDepth = BinaryTrees.maxDepth(n);
        return BinaryTrees.assemble(n, depths -> {
            long[] checks = new long[depths.length];
            ExecutorService pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
            for (int i = 0; i < depths.length; i++) {
                int idx = i;
                pool.execute(() -> checks[idx] =
                        BinaryTrees.checkBatch(depths[idx], BinaryTrees.iterations(maxDepth, depths[idx])));
            }
            pool.shutdown();
            try {
                pool.awaitTermination(1, TimeUnit.HOURS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return checks;
        });
    }
}
