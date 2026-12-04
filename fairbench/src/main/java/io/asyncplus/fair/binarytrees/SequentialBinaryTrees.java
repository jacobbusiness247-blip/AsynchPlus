package io.asyncplus.fair.binarytrees;

import java.util.List;

/** Sequential: one thread checks every batch in turn. */
public final class SequentialBinaryTrees implements BinaryTrees {
    @Override
    public List<String> run(int n) {
        int maxDepth = BinaryTrees.maxDepth(n);
        return BinaryTrees.assemble(n, depths -> {
            long[] checks = new long[depths.length];
            for (int i = 0; i < depths.length; i++) {
                checks[i] = BinaryTrees.checkBatch(depths[i], BinaryTrees.iterations(maxDepth, depths[i]));
            }
            return checks;
        });
    }
}
