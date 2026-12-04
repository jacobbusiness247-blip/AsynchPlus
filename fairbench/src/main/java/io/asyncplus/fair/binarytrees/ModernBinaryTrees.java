package io.asyncplus.fair.binarytrees;

import java.util.ArrayList;
import java.util.List;

/** Modern: one parallel stream over every (depth, chunk) task on the common pool. */
public final class ModernBinaryTrees implements BinaryTrees {
    private final int chunks;

    public ModernBinaryTrees(int chunksPerDepth) {
        this.chunks = chunksPerDepth;
    }

    private record Task(int index, int depth, int count) {
    }

    @Override
    public List<String> run(int n) {
        int maxDepth = BinaryTrees.maxDepth(n);
        return BinaryTrees.assemble(n, depths -> {
            List<Task> tasks = new ArrayList<>();
            for (int i = 0; i < depths.length; i++) {
                int total = BinaryTrees.iterations(maxDepth, depths[i]);
                int parts = Math.min(chunks, total);
                for (int p = 0; p < parts; p++) {
                    tasks.add(new Task(i, depths[i], total / parts + (p < total % parts ? 1 : 0)));
                }
            }
            long[] perTask = tasks.parallelStream().mapToLong(t -> BinaryTrees.checkBatch(t.depth(), t.count())).toArray();
            long[] checks = new long[depths.length];
            for (int k = 0; k < perTask.length; k++) {
                checks[tasks.get(k).index()] += perTask[k];
            }
            return checks;
        });
    }
}
