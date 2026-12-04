package io.asyncplus.fair.binarytrees;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Classic: a fixed pool, one task per chunk of trees, futures summed per depth. */
public final class ClassicBinaryTrees implements BinaryTrees {
    private final int chunks;

    public ClassicBinaryTrees(int chunksPerDepth) {
        this.chunks = chunksPerDepth;
    }

    @Override
    public List<String> run(int n) throws Exception {
        int maxDepth = BinaryTrees.maxDepth(n);
        ExecutorService pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
        try {
            return BinaryTrees.assemble(n, depths -> {
                List<List<Future<Long>>> futures = new ArrayList<>();
                for (int depth : depths) {
                    int total = BinaryTrees.iterations(maxDepth, depth);
                    int parts = Math.min(chunks, total);
                    List<Future<Long>> perDepth = new ArrayList<>();
                    for (int p = 0; p < parts; p++) {
                        int count = total / parts + (p < total % parts ? 1 : 0);
                        perDepth.add(pool.submit(() -> BinaryTrees.checkBatch(depth, count)));
                    }
                    futures.add(perDepth);
                }
                long[] checks = new long[depths.length];
                try {
                    for (int i = 0; i < depths.length; i++) {
                        for (Future<Long> f : futures.get(i)) {
                            checks[i] += f.get();
                        }
                    }
                } catch (InterruptedException | ExecutionException e) {
                    throw new IllegalStateException(e);
                }
                return checks;
            });
        } finally {
            pool.shutdownNow();
        }
    }
}
