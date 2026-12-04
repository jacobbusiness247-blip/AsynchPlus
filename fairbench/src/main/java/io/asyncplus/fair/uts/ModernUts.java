package io.asyncplus.fair.uts;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RecursiveTask;

/** Modern: fork/join; each task explores up to {@code budget} nodes and forks the leftover pieces. */
public final class ModernUts implements Uts {
    private final int budget;
    private final int parts;

    public ModernUts(int budget, int parts) {
        this.budget = budget;
        this.parts = parts;
    }

    @Override
    public long count(Params p) {
        return 1 + ForkJoinPool.commonPool().invoke(new Work(Uts.rootStack(p), p));
    }

    private final class Work extends RecursiveTask<Long> {
        private final long[] stack;
        private final Params p;

        Work(long[] stack, Params p) {
            this.stack = stack;
            this.p = p;
        }

        @Override
        protected Long compute() {
            Chunk c = Uts.explore(stack, budget, p);
            List<Work> children = new ArrayList<>();
            for (long[] piece : c.split(parts)) {
                children.add(new Work(piece, p));
            }
            long sum = c.count();
            for (Work w : ForkJoinTask.invokeAll(children)) {
                sum += w.join();
            }
            return sum;
        }
    }
}
