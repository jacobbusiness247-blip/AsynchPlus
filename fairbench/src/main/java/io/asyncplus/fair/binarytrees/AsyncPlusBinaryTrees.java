package io.asyncplus.fair.binarytrees;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import java.util.List;
import java.util.stream.IntStream;

/** AsyncPlus: per depth, the sum of chunk leaves; all depths in parallel. */
public final class AsyncPlusBinaryTrees implements BinaryTrees {
    private final int chunks;

    public AsyncPlusBinaryTrees(int chunksPerDepth) {
        this.chunks = chunksPerDepth;
    }

    @Override
    public List<String> run(int n) {
        int maxDepth = BinaryTrees.maxDepth(n);
        return BinaryTrees.assemble(n, depths -> {
            List<Expr<Long>> perDepth = IntStream.of(depths).mapToObj(depth -> {
                int total = BinaryTrees.iterations(maxDepth, depth);
                int parts = Math.min(chunks, total);
                return sum(IntStream.range(0, parts)
                        .mapToObj(p -> compute(() -> BinaryTrees.checkBatch(depth,
                                total / parts + (p < total % parts ? 1 : 0))))
                        .toList());
            }).toList();
            return parList(perDepth).run().stream().mapToLong(Long::longValue).toArray();
        });
    }
}
